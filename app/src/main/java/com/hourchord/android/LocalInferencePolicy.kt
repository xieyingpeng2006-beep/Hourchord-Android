package com.hourchord.android

import kotlin.math.max

/**
 * 手机端本机推理资源自适应调度纯策略（§6.4.5–6.4.7）。
 *
 * 边界声明：
 * 1. 本模块仅包含纯数据结构与确定性决策函数，不加载模型、不调用 NDK/AIDL、不发起网络请求、不写入记忆。
 * 2. 所有耗时与冷却均基于调用方注入的单调时钟（毫秒），便于 JVM 单元测试与真机校准。
 * 3. 输出的诊断摘要仅含原因码、动作与资源读数，绝不包含原文、证据片段、提示词、模型回复或凭据。
 */

internal const val MIB_BYTES: Long = 1024L * 1024L
internal const val GIB_BYTES: Long = 1024L * 1024L * 1024L
internal const val MIN_MEMORY_SAFETY_MARGIN_BYTES: Long = 512L * MIB_BYTES
internal const val MIN_DOWNLOAD_BUFFER_BYTES: Long = 300L * MIB_BYTES
internal const val THERMAL_OR_MEM_COOLDOWN_MS: Long = 120_000L
internal const val INTERACTION_STABILIZE_MS: Long = 30_000L
internal const val BATTERY_PAUSE_UNCHARGED_PCT: Int = 20
internal const val BATTERY_RESUME_UNCHARGED_PCT: Int = 25
internal const val BATTERY_HARD_FLOOR_PCT: Int = 15
internal const val MAX_INFERENCE_QUEUE_SIZE: Int = 32
internal const val MAX_INFERENCE_QUEUE_TTL_MS: Long = 24L * 60L * 60L * 1000L
internal const val MAX_RETRY_ON_CRASH_OR_TIMEOUT: Int = 1
internal const val MAX_CONSECUTIVE_PROFILE_FAILURES: Int = 2

internal enum class LocalModelTier(
    val id: String,
    val displayName: String,
    val expectedBytes: Long,
    val sizeRank: Int,
    val phase1Eligible: Boolean,
) {
    QWEN_0_8B("qwen3.5-0.8b-local", "Qwen3.5-0.8B", 532_517_120L, 1, true),
    QWEN_2B("qwen3.5-2b-local", "Qwen3.5-2B", 1_280_835_840L, 2, true),
    QWEN_4B("qwen3.5-4b-local", "Qwen3.5-4B", 2_740_937_888L, 3, false),
    QWEN_9B("qwen3.5-9b-local", "Qwen3.5-9B", 5_680_522_464L, 4, false),
}

internal enum class DeviceRamBand {
    LOW_LE_6GB,
    MID_8GB,
    HIGH_12GB,
    FLAGSHIP_16GB,
    ULTRA_GE_24GB,
}

internal enum class InferenceTaskKind {
    FIXED_INTENT,
    MEMORY_EXTRACTION,
    SECOND_PASS_VERIFY,
    BATCH_BACKLOG,
    SHORT_BENCHMARK,
}

internal enum class TaskPriority(val rank: Int) {
    USER_INITIATED(0),
    NEW_CANDIDATE(1),
    BACKLOG(2),
}

internal enum class SourceOrigin(val persistableInQueue: Boolean) {
    CHAT(true),
    DIARY(true),
    SOCIAL_NOTIFICATION(false), // §6.4.6 硬红线：社交通知原文不落盘、不进入持久队列
    BENCHMARK(false),
}

internal enum class ThermalLevel(val severity: Int) {
    UNKNOWN(-1),
    NONE(0),
    LIGHT(1),
    MODERATE(2),
    SEVERE(3),
    CRITICAL(4),
    EMERGENCY(5),
    SHUTDOWN(6),
}

internal enum class ComputeBackend {
    CPU,
    GPU_EXPERIMENTAL,
    NPU_EXPERIMENTAL,
}

/** ARM64 KleidiAI SME 加速开关（依据 phase0-v49/v50/v51 V2502A 实测：默认开约 3.81 GiB，关闭约 3.03 GiB）。 */
internal enum class SmeMode {
    ENABLED,
    DISABLED,
}

internal enum class UserInferenceMode {
    ULTRA_POWER_SAVER,
    BALANCED,
    HIGH_ACCURACY,
    CUSTOM,
}

internal enum class PolicyAction {
    DROP,
    RULES_ONLY,
    DEFER,
    RUN,
    CANCEL,
}

internal enum class PolicyReason {
    OK_RUN,
    AUTH_REVOKED,
    SOURCE_DELETED,
    SOURCE_REVISION_STALE,
    REQUEST_CANCELLED,
    FORBIDDEN_MEMORY_REFUSAL,
    GENERATION_STALE,
    TASK_EXPIRED,
    ULTRA_POWER_SAVER_MODE,
    MEMORY_LOW_FLAG,
    MEMORY_READINGS_MISSING,
    MEMORY_BUDGET_INSUFFICIENT,
    THERMAL_MODERATE_OR_HIGHER,
    THERMAL_COOLING_DOWN,
    THERMAL_LIGHT_RESTRICTED,
    THERMAL_UNKNOWN_UNATTENDED_BLOCKED,
    POWER_SAVER_ENABLED,
    BATTERY_TOO_LOW_EVEN_CHARGING,
    BATTERY_LOW_UNCHARGED,
    BATTERY_HYSTERESIS_WAIT,
    BATTERY_UNKNOWN,
    VOICE_OR_RECORDING_ACTIVE,
    MUSIC_PLAYBACK_ACTIVE,
    UI_JANK_ACTIVE,
    INTERACTION_STABILIZING,
    CHARGING_REQUIRED_BY_CUSTOM,
    IDLE_DISALLOWED_BY_CUSTOM,
    SECOND_PASS_MODE_DISALLOWED,
    NO_QUALIFIED_MODEL,
    MODEL_NOT_INSTALLED_OR_CORRUPTED,
    PROFILE_UNVERIFIED_OR_STALE,
    PROFILE_DISABLED_AFTER_FAILURES,
    DISK_SPACE_INSUFFICIENT,
    RETRY_LIMIT_EXCEEDED,
    FALLBACK_TO_RULES_NO_CLOUD,
}

internal enum class FailureKind {
    PROCESS_CRASH,
    TIMEOUT,
    CANCELLED,
    AUTH_REVOKED,
    FORMAT_FAILED,
    SENSITIVE_BLOCKED,
}

/**
 * 物理运存分档，仅用于决定本机短测顺序；忽略扩展运存，其余容量向较低档靠拢。
 */
internal fun classifyPhysicalRamBand(physicalRamBytes: Long): DeviceRamBand = when {
    physicalRamBytes >= 24L * GIB_BYTES -> DeviceRamBand.ULTRA_GE_24GB
    physicalRamBytes >= 16L * GIB_BYTES -> DeviceRamBand.FLAGSHIP_16GB
    physicalRamBytes >= 12L * GIB_BYTES -> DeviceRamBand.HIGH_12GB
    physicalRamBytes >= 8L * GIB_BYTES -> DeviceRamBand.MID_8GB
    else -> DeviceRamBand.LOW_LE_6GB
}

/**
 * 首期本机短测顺序建议：≤6GB 先保留规则；8GB 从 0.8B 开始；≥12GB 可加测 2B；绝不因高运存自动启用 4B/9B。
 */
internal fun recommendedBenchmarkOrder(
    physicalRamBytes: Long,
    userOptedInLowRamTest: Boolean = false,
): List<LocalModelTier> = when (classifyPhysicalRamBand(physicalRamBytes)) {
    DeviceRamBand.LOW_LE_6GB -> if (userOptedInLowRamTest) listOf(LocalModelTier.QWEN_0_8B) else emptyList()
    DeviceRamBand.MID_8GB -> listOf(LocalModelTier.QWEN_0_8B)
    DeviceRamBand.HIGH_12GB,
    DeviceRamBand.FLAGSHIP_16GB,
    DeviceRamBand.ULTRA_GE_24GB -> listOf(LocalModelTier.QWEN_0_8B, LocalModelTier.QWEN_2B)
}

internal data class MemoryBudgetResult(
    val availableBudgetBytes: Long,
    val safetyMarginBytes: Long,
    val validReadings: Boolean,
    val lowMemoryFlag: Boolean,
) {
    fun canFit(requiredAdditionalBytes: Long): Boolean =
        validReadings && !lowMemoryFlag && requiredAdditionalBytes >= 0L && availableBudgetBytes >= requiredAdditionalBytes
}

/**
 * 按 §6.4.5 字节级内存预算算法计算可用预算（全程防 Long 溢出）：
 * `可用预算 = max(0, availMem - threshold - max(512 MiB, totalMem / 10))`。
 * 任一读数缺失、非法或 lowMemory=true 时保守返回不可用。
 */
internal fun computeAvailableMemoryBudget(
    totalMemBytes: Long?,
    availMemBytes: Long?,
    thresholdBytes: Long?,
    lowMemory: Boolean,
): MemoryBudgetResult {
    if (totalMemBytes == null || availMemBytes == null || thresholdBytes == null ||
        totalMemBytes <= 0L || availMemBytes < 0L || thresholdBytes < 0L
    ) {
        return MemoryBudgetResult(0L, MIN_MEMORY_SAFETY_MARGIN_BYTES, validReadings = false, lowMemoryFlag = lowMemory)
    }
    // 先除 10 避免 totalMemBytes * 10 发生 64 位整数溢出
    val tenPercent = totalMemBytes / 10L
    val safetyMargin = max(MIN_MEMORY_SAFETY_MARGIN_BYTES, tenPercent)
    if (lowMemory) {
        return MemoryBudgetResult(0L, safetyMargin, validReadings = true, lowMemoryFlag = true)
    }
    // 分步减法防止 thresholdBytes + safetyMargin 加法溢出
    val afterThreshold = availMemBytes - thresholdBytes
    if (afterThreshold <= 0L) {
        return MemoryBudgetResult(0L, safetyMargin, validReadings = true, lowMemoryFlag = false)
    }
    val budget = (afterThreshold - safetyMargin).coerceAtLeast(0L)
    return MemoryBudgetResult(budget, safetyMargin, validReadings = true, lowMemoryFlag = false)
}

/**
 * 按 §6.4.6 校验模型下载所需磁盘余量（含 300 MiB 缓冲，防 Long 溢出）。
 */
internal fun checkModelDownloadSpace(
    freeDiskBytes: Long?,
    remainingDownloadBytes: Long,
    extraCopyBytes: Long = 0L,
): Boolean {
    if (freeDiskBytes == null || freeDiskBytes < 0L || remainingDownloadBytes < 0L || extraCopyBytes < 0L) {
        return false
    }
    val afterBuffer = freeDiskBytes - MIN_DOWNLOAD_BUFFER_BYTES
    if (afterBuffer < remainingDownloadBytes) return false
    return (afterBuffer - remainingDownloadBytes) >= extraCopyBytes
}

internal fun shouldRetryAfterFailure(retryCount: Int, failureKind: FailureKind): Boolean = when (failureKind) {
    FailureKind.PROCESS_CRASH, FailureKind.TIMEOUT -> retryCount < MAX_RETRY_ON_CRASH_OR_TIMEOUT
    FailureKind.CANCELLED,
    FailureKind.AUTH_REVOKED,
    FailureKind.FORMAT_FAILED,
    FailureKind.SENSITIVE_BLOCKED -> false
}

internal data class DeviceProfileKey(
    val deviceModel: String,
    val apiLevel: Int,
    val abi: String,
    val soc: String,
    val backend: ComputeBackend,
    val threads: Int,
    val ctxSize: Int,
    val modelTier: LocalModelTier,
    val modelSha256: String,
    val runtimeSha256: String,
    val smeMode: SmeMode = SmeMode.ENABLED,
    val prefixBlockTokens: Int = 768,
)

internal data class ModelRuntimeProfile(
    val key: DeviceProfileKey,
    val verified: Boolean,
    val coldAdditionalPeakBytes: Long,
    val warmAdditionalPeakBytes: Long,
    val medianLatencyMs: Long = 0L,
    val estimatedEnergyScore: Double = 1.0,
    val consecutiveFailures: Int = 0,
    val supportsLowLoadUnderLightThermal: Boolean = true,
    val conservativeBenchmarkCeiling: Boolean = false,
) {
    fun matchesEnvironment(
        deviceModel: String,
        apiLevel: Int,
        abi: String,
        soc: String,
        expectedModelSha256: String,
        expectedRuntimeSha256: String,
    ): Boolean = key.deviceModel == deviceModel &&
        key.apiLevel == apiLevel &&
        key.abi == abi &&
        key.soc == soc &&
        key.modelSha256 == expectedModelSha256 &&
        key.runtimeSha256 == expectedRuntimeSha256
}

/** 比较已验证 CPU 线程档（如 1/2/4 线程），选延迟达标且能耗较低者。 */
internal fun selectBestCpuProfile(
    profiles: List<ModelRuntimeProfile>,
    latencyTargetMs: Long = 3_000L,
): ModelRuntimeProfile? {
    val validCpu = profiles.filter {
        it.key.backend == ComputeBackend.CPU &&
            it.verified &&
            it.consecutiveFailures < MAX_CONSECUTIVE_PROFILE_FAILURES
    }
    if (validCpu.isEmpty()) return null
    val meetingLatency = validCpu.filter { it.medianLatencyMs <= latencyTargetMs }
    val pool = meetingLatency.ifEmpty { validCpu }
    return pool.minWithOrNull(compareBy<ModelRuntimeProfile> { it.estimatedEnergyScore }.thenBy { it.medianLatencyMs })
}

/** GPU/NPU 初始化失败时仅允许回退到同设备、同模型、同运行时哈希的已验证 CPU 配置。 */
internal fun fallbackToVerifiedCpu(
    failedProfile: ModelRuntimeProfile,
    allProfiles: List<ModelRuntimeProfile>,
): ModelRuntimeProfile? {
    val k = failedProfile.key
    val cpuCandidates = allProfiles.filter {
        it.key.backend == ComputeBackend.CPU &&
            it.verified &&
            it.consecutiveFailures < MAX_CONSECUTIVE_PROFILE_FAILURES &&
            it.matchesEnvironment(k.deviceModel, k.apiLevel, k.abi, k.soc, k.modelSha256, k.runtimeSha256) &&
            it.key.modelTier == k.modelTier
    }
    return selectBestCpuProfile(cpuCandidates)
}

internal data class DeviceSnapshot(
    val deviceModel: String,
    val apiLevel: Int,
    val abi: String,
    val soc: String,
    val runtimeSha256: String,
    val physicalRamBytes: Long,
    val expandedRamBytes: Long = 0L, // 仅记录供审计，严禁计入物理 RAM 或可用预算
    val totalMemBytes: Long?,
    val availMemBytes: Long?,
    val lowMemThresholdBytes: Long?,
    val lowMemory: Boolean = false,
    val thermalLevel: ThermalLevel = ThermalLevel.UNKNOWN,
    val thermalHeadroom: Float? = null, // API 30+ 辅助预警，NaN 时严格忽略
    val batteryTempC: Float? = null,
    val skinTempC: Float? = null,
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null,
    val powerSaveMode: Boolean? = null,
    val isRecordingOrVoiceActive: Boolean = false,
    val isMusicPlaying: Boolean = false,
    val uiJankDetected: Boolean = false,
    val appLocked: Boolean = false, // 锁屏/解锁绝不改变授权状态
    val freeDiskBytes: Long? = null,
)

/**
 * 基于 phase0-v50 / v51 V2502A（ARM64、4 KiB 页、2 线程、ctx=2048、768 词元缓存）实测数据构造 Q5_K_M 两档 Profile：
 * - 默认开启 SME：实测峰值约 3,902 MiB，预算阈值 3,950 MiB，23 题中位约 10.40s；
 * - 关闭 SME：实测峰值约 3,108 MiB，预算阈值 3,150 MiB，23 题中位约 11.37s（加压两轮总耗时代价 +0.71%/+1.84%）。
 */
internal fun v51MeasuredArm64Q5Profiles(
    deviceModel: String,
    apiLevel: Int,
    soc: String,
    modelSha256: String,
    runtimeSha256: String,
    verified: Boolean = false,
): List<ModelRuntimeProfile> = listOf(
    ModelRuntimeProfile(
        key = DeviceProfileKey(
            deviceModel = deviceModel,
            apiLevel = apiLevel,
            abi = "arm64-v8a",
            soc = soc,
            backend = ComputeBackend.CPU,
            threads = 2,
            ctxSize = 2048,
            modelTier = LocalModelTier.QWEN_2B,
            modelSha256 = modelSha256,
            runtimeSha256 = runtimeSha256,
            smeMode = SmeMode.ENABLED,
        ),
        verified = verified,
        coldAdditionalPeakBytes = 3_950L * MIB_BYTES,
        warmAdditionalPeakBytes = 320L * MIB_BYTES,
        medianLatencyMs = 10_400L,
        estimatedEnergyScore = 1.0,
    ),
    ModelRuntimeProfile(
        key = DeviceProfileKey(
            deviceModel = deviceModel,
            apiLevel = apiLevel,
            abi = "arm64-v8a",
            soc = soc,
            backend = ComputeBackend.CPU,
            threads = 2,
            ctxSize = 2048,
            modelTier = LocalModelTier.QWEN_2B,
            modelSha256 = modelSha256,
            runtimeSha256 = runtimeSha256,
            smeMode = SmeMode.DISABLED,
        ),
        verified = verified,
        coldAdditionalPeakBytes = 3_150L * MIB_BYTES,
        warmAdditionalPeakBytes = 320L * MIB_BYTES,
        medianLatencyMs = 11_370L,
        estimatedEnergyScore = 1.08,
    ),
)

/**
 * 基于 inferqa 112–117 V2502A（arm64-v8a、android_armv8.6_1、关闭 SME、144 题覆盖）实测数据的默认单档 Profile：
 * - 96 题对照中位 15.07 s、峰值 PSS 3,076.6 MiB（冷峰预算 3,150 MiB、热增量 320 MiB）；
 * - 离电两轮较 A 档（v9.2 + SME）耗电少 10.92%、耗时短 12.09%。
 */
internal fun v117MeasuredArm64V86Q5Profile(
    deviceModel: String,
    apiLevel: Int,
    soc: String,
    modelSha256: String,
    runtimeSha256: String,
    verified: Boolean = false,
): ModelRuntimeProfile = ModelRuntimeProfile(
    key = DeviceProfileKey(
        deviceModel = deviceModel,
        apiLevel = apiLevel,
        abi = "arm64-v8a",
        soc = soc,
        backend = ComputeBackend.CPU,
        threads = 2,
        ctxSize = 2048,
        modelTier = LocalModelTier.QWEN_2B,
        modelSha256 = modelSha256,
        runtimeSha256 = runtimeSha256,
        smeMode = SmeMode.DISABLED,
    ),
    verified = verified,
    coldAdditionalPeakBytes = 3_150L * MIB_BYTES,
    warmAdditionalPeakBytes = 320L * MIB_BYTES,
    medianLatencyMs = 15_070L,
    estimatedEnergyScore = 0.89,
)

internal data class InstalledModelState(
    val tier: LocalModelTier,
    val installed: Boolean,
    val checksumVerified: Boolean,
    val sha256: String,
    val fileBytes: Long,
)

internal data class InstalledModelCatalog(
    val models: Map<LocalModelTier, InstalledModelState>,
    val qualityGates: Map<InferenceTaskKind, Set<LocalModelTier>>,
    val profiles: List<ModelRuntimeProfile>,
    val activeLoadedTier: LocalModelTier? = null,
    val activeLoadedSha256: String? = null,
    val activeRequestGeneration: Long = 0L,
    val activeLoadedSmeMode: SmeMode? = null,
    val activeProfileKey: DeviceProfileKey? = null,
)

internal data class UserInferencePrefs(
    val mode: UserInferenceMode = UserInferenceMode.BALANCED,
    val userSelectedMaxTier: LocalModelTier? = null,
    val allowExperimentalTier4B: Boolean = false,
    val customMaxThreads: Int? = null,
    val customChargingOnly: Boolean = false,
    val customAllowIdleProcessing: Boolean = true,
)

internal data class InferenceTaskRequest(
    val requestId: String,
    val generation: Long,
    val sourceId: String,
    val sourceRevision: Long,
    val expectedSourceRevision: Long,
    val sourceDeleted: Boolean = false,
    val sourceOrigin: SourceOrigin = SourceOrigin.CHAT,
    val authVersion: Long = 1L,
    val currentAuthVersion: Long = 1L,
    val authGranted: Boolean = true,
    val cancelled: Boolean = false,
    val userRefusedMemory: Boolean = false,
    val kind: InferenceTaskKind = InferenceTaskKind.MEMORY_EXTRACTION,
    val priority: TaskPriority = TaskPriority.NEW_CANDIDATE,
    val createdAtMs: Long = 0L,
    val expiresAtMs: Long = MAX_INFERENCE_QUEUE_TTL_MS,
    val retryCount: Int = 0,
    val isCurrentlyRunning: Boolean = false,
)

internal data class SchedulerState(
    val lastThermalOrMemViolationMs: Long? = null,
    val healthySinceMs: Long? = null,
    val batteryPausedByLowLevel: Boolean = false,
    val lastInteractionBusyMs: Long? = null,
    val inFlightRequestId: String? = null,
    val inFlightGeneration: Long? = null,
)

internal data class PolicyDecision(
    val action: PolicyAction,
    val reason: PolicyReason,
    val selectedTier: LocalModelTier? = null,
    val selectedProfile: ModelRuntimeProfile? = null,
    val shouldUnloadModel: Boolean = false,
    val invalidateStaleResults: Boolean = false,
    val nextCheckAfterMs: Long? = null,
    val recoveryCondition: String = "",
    val nextState: SchedulerState,
    val allowCloudFallback: Boolean = false, // §6.4.6 铁律：永远为 false
    val safeLogSummary: String,
    val smeDowngraded: Boolean = false,
)

private fun buildSafeLog(
    action: PolicyAction,
    reason: PolicyReason,
    tier: LocalModelTier?,
    profile: ModelRuntimeProfile?,
    device: DeviceSnapshot,
    budgetBytes: Long,
    shouldUnload: Boolean,
): String = buildString {
    append("action=").append(action.name)
    append(" reason=").append(reason.name)
    append(" tier=").append(tier?.id ?: "none")
    append(" sme=").append(profile?.key?.smeMode?.name ?: "none")
    append(" unload=").append(shouldUnload)
    append(" api=").append(device.apiLevel)
    append(" thermal=").append(device.thermalLevel.name)
    append(" batt=").append(device.batteryPercent?.toString() ?: "unknown")
    append(" chg=").append(device.isCharging?.toString() ?: "unknown")
    append(" pwrSave=").append(device.powerSaveMode?.toString() ?: "unknown")
    append(" budgetMB=").append(budgetBytes / MIB_BYTES)
}

/**
 * 手机端本机推理自适应调度核心纯函数（按 §6.4.5 表格自上而下严格评估）。
 */
internal fun decideLocalInference(
    device: DeviceSnapshot,
    task: InferenceTaskRequest,
    prefs: UserInferencePrefs,
    catalog: InstalledModelCatalog,
    state: SchedulerState,
    nowMs: Long,
): PolicyDecision {
    val budget = computeAvailableMemoryBudget(
        totalMemBytes = device.totalMemBytes,
        availMemBytes = device.availMemBytes,
        thresholdBytes = device.lowMemThresholdBytes,
        lowMemory = device.lowMemory,
    )

    fun result(
        action: PolicyAction,
        reason: PolicyReason,
        tier: LocalModelTier? = null,
        profile: ModelRuntimeProfile? = null,
        unload: Boolean = false,
        invalidate: Boolean = false,
        nextAfter: Long? = null,
        recovery: String = "",
        nextState: SchedulerState = state,
        smeDowngraded: Boolean = false,
    ): PolicyDecision = PolicyDecision(
        action = action,
        reason = reason,
        selectedTier = tier,
        selectedProfile = profile,
        shouldUnloadModel = unload,
        invalidateStaleResults = invalidate,
        nextCheckAfterMs = nextAfter,
        recoveryCondition = recovery,
        nextState = nextState,
        allowCloudFallback = false,
        safeLogSummary = buildSafeLog(action, reason, tier, profile, device, budget.availableBudgetBytes, unload),
        smeDowngraded = smeDowngraded,
    )

    // -----------------------------------------------------------------------
    // 1. 最高优先级：撤权、来源删除/修订过期、取消、禁止记忆、请求代次过期、任务超时
    //    注意：device.appLocked（锁屏/解锁）绝不改变授权状态。
    // -----------------------------------------------------------------------
    val dropReason = when {
        !task.authGranted || task.authVersion != task.currentAuthVersion -> PolicyReason.AUTH_REVOKED
        task.sourceDeleted -> PolicyReason.SOURCE_DELETED
        task.sourceRevision != task.expectedSourceRevision -> PolicyReason.SOURCE_REVISION_STALE
        task.cancelled -> PolicyReason.REQUEST_CANCELLED
        task.userRefusedMemory -> PolicyReason.FORBIDDEN_MEMORY_REFUSAL
        task.generation < catalog.activeRequestGeneration -> PolicyReason.GENERATION_STALE
        nowMs > task.expiresAtMs -> PolicyReason.TASK_EXPIRED
        task.retryCount > MAX_RETRY_ON_CRASH_OR_TIMEOUT -> PolicyReason.RETRY_LIMIT_EXCEEDED
        else -> null
    }
    if (dropReason != null) {
        val action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DROP
        val clearInFlight = if (state.inFlightRequestId == task.requestId) {
            state.copy(inFlightRequestId = null, inFlightGeneration = null)
        } else {
            state
        }
        return result(
            action = action,
            reason = dropReason,
            unload = false,
            invalidate = true,
            recovery = "仅新授权且仍有效的新请求可处理，旧任务不复活",
            nextState = clearInFlight,
        )
    }

    // -----------------------------------------------------------------------
    // 2. 用户模式：极致省电立即停止并卸载模型
    // -----------------------------------------------------------------------
    if (prefs.mode == UserInferenceMode.ULTRA_POWER_SAVER) {
        val action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.RULES_ONLY
        return result(
            action = action,
            reason = PolicyReason.ULTRA_POWER_SAVER_MODE,
            unload = catalog.activeLoadedTier != null || task.isCurrentlyRunning,
            recovery = "退出极致省电模式后恢复评估",
        )
    }

    // -----------------------------------------------------------------------
    // 3. 系统热状态与内存全局压力（API 28 无热状态；API 30+ headroom NaN 忽略）
    //    充电、息屏、高精度模式均不得覆盖本条保护，且绝不换小模型硬冲温控。
    // -----------------------------------------------------------------------
    val effectiveThermal = if (device.apiLevel < 29) ThermalLevel.UNKNOWN else device.thermalLevel
    val validHeadroom = if (device.apiLevel >= 30 && device.thermalHeadroom != null && !device.thermalHeadroom.isNaN()) {
        device.thermalHeadroom
    } else {
        null
    }
    val thermalModerateOrWorse = effectiveThermal.severity >= ThermalLevel.MODERATE.severity ||
        (validHeadroom != null && validHeadroom >= 1.0f)

    if (thermalModerateOrWorse || !budget.validReadings || budget.lowMemoryFlag) {
        val reason = when {
            thermalModerateOrWorse -> PolicyReason.THERMAL_MODERATE_OR_HIGHER
            !budget.validReadings -> PolicyReason.MEMORY_READINGS_MISSING
            else -> PolicyReason.MEMORY_LOW_FLAG
        }
        val nextSt = state.copy(
            lastThermalOrMemViolationMs = nowMs,
            healthySinceMs = null,
            inFlightRequestId = if (task.isCurrentlyRunning) null else state.inFlightRequestId,
            inFlightGeneration = if (task.isCurrentlyRunning) null else state.inFlightGeneration,
        )
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DEFER,
            reason = reason,
            unload = true,
            nextAfter = nowMs + THERMAL_OR_MEM_COOLDOWN_MS,
            recovery = "温控降至 LIGHT 以下且内存健康持续 120 秒后重新核算预算",
            nextState = nextSt,
        )
    }

    // 冷却期检查：必须连续健康满 120 秒，期间再次触发已在上面重置 healthySinceMs
    var workingState = state
    if (workingState.lastThermalOrMemViolationMs != null) {
        val healthyStart = workingState.healthySinceMs ?: nowMs
        workingState = workingState.copy(healthySinceMs = healthyStart)
        val elapsedHealthy = nowMs - healthyStart
        if (elapsedHealthy < THERMAL_OR_MEM_COOLDOWN_MS) {
            return result(
                action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DEFER,
                reason = PolicyReason.THERMAL_COOLING_DOWN,
                unload = catalog.activeLoadedTier != null,
                nextAfter = healthyStart + THERMAL_OR_MEM_COOLDOWN_MS,
                recovery = "健康状态需连续保持 120 秒后再评估",
                nextState = workingState,
            )
        }
        // 已完整度过 120 秒连续健康期，解除冷却锁
        workingState = workingState.copy(lastThermalOrMemViolationMs = null, healthySinceMs = null)
    }

    // -----------------------------------------------------------------------
    // 4. 省电模式（覆盖充电）、电量未知、电量 <15%（插电也暂停）、未充电 20%/25% 迟滞
    // -----------------------------------------------------------------------
    if (device.powerSaveMode == true) {
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.RULES_ONLY,
            reason = PolicyReason.POWER_SAVER_ENABLED,
            unload = catalog.activeLoadedTier != null || task.isCurrentlyRunning,
            recovery = "关闭系统省电模式后恢复评估",
            nextState = workingState,
        )
    }
    val batt = device.batteryPercent
    val charging = device.isCharging
    if (batt == null || charging == null || batt !in 0..100) {
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.RULES_ONLY,
            reason = PolicyReason.BATTERY_UNKNOWN,
            unload = catalog.activeLoadedTier != null || task.isCurrentlyRunning,
            recovery = "获取到有效电量与充电状态后重评",
            nextState = workingState,
        )
    }
    if (batt < BATTERY_HARD_FLOOR_PCT) {
        val pausedState = workingState.copy(batteryPausedByLowLevel = true)
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.RULES_ONLY,
            reason = PolicyReason.BATTERY_TOO_LOW_EVEN_CHARGING,
            unload = catalog.activeLoadedTier != null || task.isCurrentlyRunning,
            recovery = "电量恢复至至少 15%（插电）或 ≥25%（未充电）后重评",
            nextState = pausedState,
        )
    }
    if (!charging && batt <= BATTERY_PAUSE_UNCHARGED_PCT) {
        val pausedState = workingState.copy(batteryPausedByLowLevel = true)
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.RULES_ONLY,
            reason = PolicyReason.BATTERY_LOW_UNCHARGED,
            unload = catalog.activeLoadedTier != null || task.isCurrentlyRunning,
            recovery = "未充电需恢复至 ≥25%，或接入电源且电量 ≥15%",
            nextState = pausedState,
        )
    }
    if (workingState.batteryPausedByLowLevel) {
        if (!charging && batt < BATTERY_RESUME_UNCHARGED_PCT) {
            return result(
                action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.RULES_ONLY,
                reason = PolicyReason.BATTERY_HYSTERESIS_WAIT,
                unload = catalog.activeLoadedTier != null || task.isCurrentlyRunning,
                recovery = "未充电电量达到 25% 或接通充电后恢复，避免频繁装卸",
                nextState = workingState,
            )
        }
        workingState = workingState.copy(batteryPausedByLowLevel = false)
    }

    // -----------------------------------------------------------------------
    // 5. 前台语音/录音、后台音乐播放、界面卡顿让路 + 30 秒稳定窗口
    // -----------------------------------------------------------------------
    if (device.isRecordingOrVoiceActive) {
        val busyState = workingState.copy(lastInteractionBusyMs = nowMs)
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DEFER,
            reason = PolicyReason.VOICE_OR_RECORDING_ACTIVE,
            unload = false,
            nextAfter = nowMs + INTERACTION_STABILIZE_MS,
            recovery = "录音与语音识别结束并稳定 30 秒后重查",
            nextState = busyState,
        )
    }
    if (device.isMusicPlaying && task.priority != TaskPriority.USER_INITIATED) {
        val busyState = workingState.copy(lastInteractionBusyMs = nowMs)
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DEFER,
            reason = PolicyReason.MUSIC_PLAYBACK_ACTIVE,
            unload = false,
            nextAfter = nowMs + INTERACTION_STABILIZE_MS,
            recovery = "后台音乐播放结束并稳定 30 秒后重查静默抽取",
            nextState = busyState,
        )
    }
    if (device.uiJankDetected && (task.kind == InferenceTaskKind.BATCH_BACKLOG || task.priority != TaskPriority.USER_INITIATED)) {
        val busyState = workingState.copy(lastInteractionBusyMs = nowMs)
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DEFER,
            reason = PolicyReason.UI_JANK_ACTIVE,
            unload = false,
            nextAfter = nowMs + INTERACTION_STABILIZE_MS,
            recovery = "交互恢复流畅并稳定 30 秒后重查",
            nextState = busyState,
        )
    }
    val busySince = workingState.lastInteractionBusyMs
    if (busySince != null) {
        val quietElapsed = nowMs - busySince
        if (quietElapsed < INTERACTION_STABILIZE_MS) {
            return result(
                action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DEFER,
                reason = PolicyReason.INTERACTION_STABILIZING,
                unload = false,
                nextAfter = busySince + INTERACTION_STABILIZE_MS,
                recovery = "前台高负载结束满 30 秒后再评估",
                nextState = workingState,
            )
        }
        workingState = workingState.copy(lastInteractionBusyMs = null)
    }

    // -----------------------------------------------------------------------
    // 6. 温控 LIGHT 与热状态未知（含 API 28 无系统热 API）
    // -----------------------------------------------------------------------
    if (effectiveThermal == ThermalLevel.LIGHT &&
        (task.kind == InferenceTaskKind.BATCH_BACKLOG || task.kind == InferenceTaskKind.SECOND_PASS_VERIFY)
    ) {
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DEFER,
            reason = PolicyReason.THERMAL_LIGHT_RESTRICTED,
            unload = false,
            recovery = "温控降至 NONE 后恢复批处理与二次复核",
            nextState = workingState,
        )
    }
    if (effectiveThermal == ThermalLevel.UNKNOWN && task.priority != TaskPriority.USER_INITIATED) {
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.RULES_ONLY,
            reason = PolicyReason.THERMAL_UNKNOWN_UNATTENDED_BLOCKED,
            unload = false,
            recovery = "热信号恢复前关闭无人值守推理，仅保留规则或用户主动发起的受限测试",
            nextState = workingState,
        )
    }

    // -----------------------------------------------------------------------
    // 7. 用户模式与自定义收紧条件（自定义只收紧，不放宽保护）
    // -----------------------------------------------------------------------
    if (task.kind == InferenceTaskKind.SECOND_PASS_VERIFY && prefs.mode == UserInferenceMode.BALANCED) {
        return result(
            action = PolicyAction.RULES_ONLY,
            reason = PolicyReason.SECOND_PASS_MODE_DISALLOWED,
            recovery = "智能均衡默认不触发二次复核，疑难项交用户确认",
            nextState = workingState,
        )
    }
    if (prefs.mode == UserInferenceMode.CUSTOM) {
        if (prefs.customChargingOnly && !charging) {
            return result(
                action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DEFER,
                reason = PolicyReason.CHARGING_REQUIRED_BY_CUSTOM,
                recovery = "接入电源后满足自定义仅充电运行策略",
                nextState = workingState,
            )
        }
        if (!prefs.customAllowIdleProcessing && task.priority == TaskPriority.BACKLOG) {
            return result(
                action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.DEFER,
                reason = PolicyReason.IDLE_DISALLOWED_BY_CUSTOM,
                recovery = "自定义策略已关闭闲时积压处理",
                nextState = workingState,
            )
        }
    }

    // -----------------------------------------------------------------------
    // 8. 先看任务质量门槛 → 再滤已安装校验 → 再滤已验证配置 → 再核字节级内存预算
    //    铁律：若小模型未过该任务质量验收，绝不为了省电/省内存降级给小模型，也不转 API。
    // -----------------------------------------------------------------------
    val qualifiedTiers = catalog.qualityGates[task.kind].orEmpty()
    if (qualifiedTiers.isEmpty()) {
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.RULES_ONLY,
            reason = PolicyReason.NO_QUALIFIED_MODEL,
            recovery = "当前任务暂无通过质量验收的本机模型，保留规则与人工确认",
            nextState = workingState,
        )
    }

    val maxAllowedRank = prefs.userSelectedMaxTier?.sizeRank ?: LocalModelTier.QWEN_2B.sizeRank
    val orderedQualified = qualifiedTiers
        .filter { tier ->
            // 9B 首期绝不自动启用；4B 需用户显式许可且在选型上限内
            tier != LocalModelTier.QWEN_9B &&
                (tier.phase1Eligible || (tier == LocalModelTier.QWEN_4B && prefs.allowExperimentalTier4B)) &&
                tier.sizeRank <= maxAllowedRank
        }
        .sortedBy { it.sizeRank }

    if (orderedQualified.isEmpty()) {
        return result(
            action = if (task.isCurrentlyRunning) PolicyAction.CANCEL else PolicyAction.RULES_ONLY,
            reason = PolicyReason.NO_QUALIFIED_MODEL,
            recovery = "在用户允许的模型档位内无验收达标模型，保留规则与确认",
            nextState = workingState,
        )
    }

    var lastRejectReason = PolicyReason.MODEL_NOT_INSTALLED_OR_CORRUPTED
    for (tier in orderedQualified) {
        val installed = catalog.models[tier]
        if (installed == null || !installed.installed || !installed.checksumVerified) {
            lastRejectReason = PolicyReason.MODEL_NOT_INSTALLED_OR_CORRUPTED
            continue
        }
        val matchingProfiles = catalog.profiles.filter { p ->
            p.key.modelTier == tier &&
                p.matchesEnvironment(
                    deviceModel = device.deviceModel,
                    apiLevel = device.apiLevel,
                    abi = device.abi,
                    soc = device.soc,
                    expectedModelSha256 = installed.sha256,
                    expectedRuntimeSha256 = device.runtimeSha256,
                ) &&
                (prefs.customMaxThreads == null || p.key.threads <= prefs.customMaxThreads)
        }
        if (matchingProfiles.isEmpty()) {
            lastRejectReason = PolicyReason.PROFILE_UNVERIFIED_OR_STALE
            continue
        }
        val healthyProfiles = matchingProfiles.filter { it.consecutiveFailures < MAX_CONSECUTIVE_PROFILE_FAILURES }
        if (healthyProfiles.isEmpty()) {
            lastRejectReason = PolicyReason.PROFILE_DISABLED_AFTER_FAILURES
            continue
        }
        val usableProfiles = healthyProfiles.filter { p ->
            val okForVerification = p.verified || (task.kind == InferenceTaskKind.SHORT_BENCHMARK && p.conservativeBenchmarkCeiling)
            val okForLight = effectiveThermal != ThermalLevel.LIGHT || p.supportsLowLoadUnderLightThermal
            okForVerification && okForLight
        }
        if (usableProfiles.isEmpty()) {
            lastRejectReason = if (effectiveThermal == ThermalLevel.LIGHT) {
                PolicyReason.THERMAL_LIGHT_RESTRICTED
            } else {
                PolicyReason.PROFILE_UNVERIFIED_OR_STALE
            }
            continue
        }
        fun isWarmFor(p: ModelRuntimeProfile): Boolean =
            catalog.activeLoadedTier == tier &&
                catalog.activeLoadedSha256 == installed.sha256 &&
                catalog.activeLoadedSmeMode == p.key.smeMode &&
                catalog.activeProfileKey == p.key

        val fittingProfiles = usableProfiles.filter { p ->
            val requiredBytes = if (isWarmFor(p)) p.warmAdditionalPeakBytes else p.coldAdditionalPeakBytes
            budget.canFit(requiredBytes)
        }
        if (fittingProfiles.isEmpty()) {
            lastRejectReason = PolicyReason.MEMORY_BUDGET_INSUFFICIENT
            continue
        }
        val chosenProfile = selectBestCpuProfile(fittingProfiles) ?: fittingProfiles.first()
        val isWarmReuse = isWarmFor(chosenProfile)

        // 若需要切换不同模型或 SME 缓冲档位，先卸载旧实例
        val mustUnloadOld = catalog.activeLoadedTier != null && !isWarmReuse
        val smeDowngraded = chosenProfile.key.smeMode == SmeMode.DISABLED &&
            usableProfiles.any { it.key.smeMode == SmeMode.ENABLED }
        return result(
            action = PolicyAction.RUN,
            reason = PolicyReason.OK_RUN,
            tier = tier,
            profile = chosenProfile,
            unload = mustUnloadOld,
            recovery = "运行期间如遇内存/温控/交互恶化立即重评并降级",
            nextState = workingState.copy(inFlightRequestId = task.requestId, inFlightGeneration = task.generation),
            smeDowngraded = smeDowngraded,
        )
    }

    val fallbackAction = when {
        task.isCurrentlyRunning -> PolicyAction.CANCEL
        lastRejectReason == PolicyReason.MEMORY_BUDGET_INSUFFICIENT -> PolicyAction.DEFER
        else -> PolicyAction.RULES_ONLY
    }
    return result(
        action = fallbackAction,
        reason = lastRejectReason,
        unload = lastRejectReason == PolicyReason.MEMORY_BUDGET_INSUFFICIENT && catalog.activeLoadedTier != null,
        nextAfter = if (lastRejectReason == PolicyReason.MEMORY_BUDGET_INSUFFICIENT) nowMs + THERMAL_OR_MEM_COOLDOWN_MS else null,
        recovery = "条件满足或完成模型校准后再评估；不降级到未达标小模型，不转交云端",
        nextState = workingState,
    )
}

/**
 * 内存待办推理队列模型（§6.4.6）：
 * 上限 32 项、按 (sourceId, sourceRevision) 去重、24 小时过期、社交通知严禁落盘。
 */
internal class InferenceTaskQueue(
    private val maxSize: Int = MAX_INFERENCE_QUEUE_SIZE,
    private val ttlMs: Long = MAX_INFERENCE_QUEUE_TTL_MS,
) {
    private val items = mutableListOf<InferenceTaskRequest>()

    fun size(): Int = items.size

    fun enqueue(request: InferenceTaskRequest, nowMs: Long): Boolean {
        purgeExpired(nowMs)
        // 同来源旧版本直接覆盖去重
        items.removeAll { it.sourceId == request.sourceId && it.sourceRevision <= request.sourceRevision }
        if (items.size >= maxSize) return false
        val bounded = if (request.expiresAtMs - request.createdAtMs > ttlMs) {
            request.copy(expiresAtMs = request.createdAtMs + ttlMs)
        } else {
            request
        }
        items.add(bounded)
        return true
    }

    fun purgeExpired(nowMs: Long): Int {
        val before = items.size
        items.removeAll { nowMs > it.expiresAtMs }
        return before - items.size
    }

    fun cancelBySource(sourceId: String): Int {
        val before = items.size
        items.removeAll { it.sourceId == sourceId }
        return before - items.size
    }

    fun cancelByAuthRevisionBefore(currentAuthVersion: Long): Int {
        val before = items.size
        items.removeAll { it.authVersion < currentAuthVersion }
        return before - items.size
    }

    /** 仅返回允许持久化的任务引用（严禁包含社交通知）。 */
    fun persistableSnapshot(nowMs: Long): List<InferenceTaskRequest> {
        purgeExpired(nowMs)
        return items.filter { it.sourceOrigin.persistableInQueue }
    }

    /** 按优先级（用户主动 > 新候选 > 积压）再按创建时间出队。 */
    fun pollNext(nowMs: Long): InferenceTaskRequest? {
        purgeExpired(nowMs)
        val next = items.minWithOrNull(compareBy<InferenceTaskRequest> { it.priority.rank }.thenBy { it.createdAtMs })
            ?: return null
        items.remove(next)
        return next
    }
}
