package com.hourchord.android

import android.app.Application
import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

// 统一实时采样硬件门控信号，供客户端、服务端与诊断后端复用；读取失败保守兜底。
internal fun Context.readLiveInferGateSnapshot(): InferDeviceGateSnapshot {
    val power = runCatching { getSystemService(PowerManager::class.java) }.getOrNull()
    val batt = runCatching { getSystemService(BatteryManager::class.java) }.getOrNull()
    val audio = runCatching { getSystemService(AudioManager::class.java) }.getOrNull()
    val thermal = if (Build.VERSION.SDK_INT >= 29 && power != null) {
        runCatching {
            val status = power.currentThermalStatus
            ThermalLevel.entries.firstOrNull { it.severity == status } ?: ThermalLevel.UNKNOWN
        }.getOrDefault(ThermalLevel.UNKNOWN)
    } else {
        ThermalLevel.UNKNOWN
    }
    val powerSave = power?.let { runCatching { it.isPowerSaveMode }.getOrDefault(true) } ?: true
    val charging = batt?.let { runCatching { it.isCharging }.getOrDefault(false) } ?: false
    val batteryPct = batt?.let {
        runCatching {
            it.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { pct -> pct in 0..100 }
        }.getOrNull()
    }
    val voiceActive = audio?.let {
        runCatching {
            it.mode != AudioManager.MODE_NORMAL || it.activeRecordingConfigurations.isNotEmpty()
        }.getOrDefault(true)
    } ?: true
    val musicPlaying = audio?.let {
        runCatching { it.isMusicActive }.getOrDefault(true)
    } ?: true
    return InferDeviceGateSnapshot(
        thermalLevel = thermal,
        powerSaverEnabled = powerSave,
        charging = charging,
        batteryPercent = batteryPct,
        voiceOrRecordingActive = voiceActive,
        musicPlaying = musicPlaying,
    )
}

/**
 * 独立 `:infer` 进程的非导出同 UID AIDL 推理服务。
 * 严禁启动任何 HTTP/TCP loopback 服务，不在日志输出任何原文、提示词或模型输出。
 * 主工程在 `arm64-v8a` 上按需加载 6 库多变体原生运行时（`android_armv8.6_1` 首选、`android_armv8.0_1` 兜底）；
 * 非 `arm64-v8a` 或缺少原生库时明确返回 `UNAVAILABLE_NO_NATIVE_LIB` 降级规则引擎。
 */
class LocalInferenceService : Service() {
    companion object {
        internal const val PROTOCOL_VERSION = 3
        internal const val KEY_TOKEN = "token"
        internal const val KEY_DEADLINE = "deadline_elapsed"
        internal const val DEFAULT_IDLE_TIMEOUT_MS = 90_000L
        internal const val EXTRA_DEBUG_IDLE_TIMEOUT_MS = "debug_idle_timeout_ms"

        internal const val KEY_REQUEST_ID = "request_id"
        internal const val KEY_TASK_TYPE = "task_type"
        internal const val KEY_PROMPT = "prompt"
        internal const val KEY_GRAMMAR = "gbnf_sha256"
        internal const val KEY_CTX_SIZE = "ctx_size"
        internal const val KEY_THREADS = "threads"
        internal const val KEY_MAX_TOKENS = "max_tokens"
        internal const val KEY_CACHE_PROMPT = "cache_prompt"
        internal const val KEY_ENABLE_THINKING = "enable_thinking"
        internal const val KEY_SME_MODE = "sme_mode"
        internal const val KEY_PREFIX_BLOCK_TOKENS = "prefix_block_tokens"
        internal const val KEY_MODEL_SHA256 = "model_sha256"
        internal const val KEY_DIAGNOSTIC_VARIANT = "diagnostic_variant"
        internal const val KEY_THERMAL_LEVEL = "thermal_level"
        internal const val KEY_POWER_SAVER = "power_saver"
        internal const val KEY_CHARGING = "charging"
        internal const val KEY_BATTERY_PCT = "battery_pct"
        internal const val KEY_VOICE_ACTIVE = "voice_active"
        internal const val KEY_MUSIC_PLAYING = "music_playing"
        internal const val KEY_FOREGROUND_USER = "foreground_user"
        internal const val KEY_DEBUG_SIMULATE_CRASH = "debug_simulate_crash"

        internal const val KEY_OK = "ok"
        internal const val KEY_RAW_OUTPUT = "raw_output"
        internal const val KEY_ERROR_CODE = "error_code"
        internal const val KEY_POLICY_REASON = "policy_reason"
        internal const val KEY_LATENCY_MS = "latency_ms"
        internal const val KEY_FALLBACK_TO_RULES = "fallback_to_rules"
        internal const val KEY_SME_MODE_USED = "sme_mode_used"
        internal const val KEY_SERVICE_PID = "service_pid"
        internal const val KEY_BACKEND_VARIANT = "backend_variant"

        internal const val KEY_SERVICE_UID = "service_uid"
        internal const val KEY_PROCESS_NAME = "process_name"
        internal const val KEY_STATE = "state"
        internal const val KEY_NATIVE_LIB_LOADED = "native_lib_loaded"
        internal const val KEY_PROTOCOL_VERSION = "protocol_version"
        internal const val KEY_IDLE_TIMEOUT_MS = "idle_timeout_ms"
        internal const val KEY_UNLOADED = "unloaded"
        internal const val KEY_RECYCLED = "recycled"

        private const val BATTERY_UNKNOWN_SENTINEL = -1
    }

    private val backend by lazy { createInferBackend(this) }
    private val controller by lazy { LocalInferSessionController(
        ownUid = Process.myUid(),
        idleTimeoutMs = DEFAULT_IDLE_TIMEOUT_MS,
        backend = backend,
    ) }

    @Volatile
    private var serviceIdleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS

    @Volatile
    private var pendingProcessExit: Boolean = false

    private val schedulerLock = Any()
    private val idleScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "hc-infer-idle").apply { isDaemon = true }
    }
    private var idleFuture: ScheduledFuture<*>? = null

    private fun requireSameUidOrThrow() {
        val callingUid = Binder.getCallingUid()
        if (!verifySameUidCaller(callingUid, Process.myUid())) {
            throw SecurityException("拒绝非同 UID 调用方访问 :infer")
        }
    }

    private fun scheduleIdleCheck() {
        synchronized(schedulerLock) {
            idleFuture?.cancel(false)
            val delay = serviceIdleTimeoutMs
            if (idleScheduler.isShutdown) return
            idleFuture = idleScheduler.schedule({
                if (controller.checkIdleShutdown(SystemClock.elapsedRealtime(), delay)) {
                    stopSelf()
                }
            }, delay, TimeUnit.MILLISECONDS)
        }
    }

    private fun responseToBundle(response: LocalInferResponse): Bundle = Bundle().apply {
        putString(KEY_REQUEST_ID, response.requestId)
        putBoolean(KEY_OK, response.ok)
        putString(KEY_RAW_OUTPUT, response.rawOutput)
        putString(KEY_ERROR_CODE, response.errorCode?.name)
        putString(KEY_POLICY_REASON, response.policyReason?.name)
        putLong(KEY_LATENCY_MS, response.latencyMs)
        putBoolean(KEY_FALLBACK_TO_RULES, response.fallbackToRules)
        putString(KEY_SME_MODE_USED, response.smeModeUsed?.name)
        putInt(KEY_SERVICE_PID, Process.myPid())
        putString(KEY_BACKEND_VARIANT, response.backendVariantUsed)
    }

    private val binder = object : ILocalInferenceService.Stub() {
        override fun healthCheck(): Bundle {
            requireSameUidOrThrow()
            return Bundle().apply {
                putInt(KEY_SERVICE_PID, Process.myPid())
                putInt(KEY_SERVICE_UID, Process.myUid())
                putString(KEY_PROCESS_NAME, Application.getProcessName())
                putString(KEY_STATE, controller.state.name)
                putBoolean(KEY_NATIVE_LIB_LOADED, backend != null)
                putInt(KEY_PROTOCOL_VERSION, PROTOCOL_VERSION)
                putLong(KEY_IDLE_TIMEOUT_MS, serviceIdleTimeoutMs)
            }
        }

        override fun infer(request: Bundle?): Bundle {
            val callingUid = Binder.getCallingUid()
            if (!verifySameUidCaller(callingUid, Process.myUid())) {
                return responseToBundle(
                    LocalInferResponse(
                        requestId = request?.getString(KEY_REQUEST_ID).orEmpty(),
                        ok = false,
                        errorCode = LocalInferErrorCode.UNAUTHORIZED_CALLER,
                        fallbackToRules = true,
                    ),
                )
            }
            if (request == null) {
                return responseToBundle(
                    LocalInferResponse(
                        requestId = "",
                        ok = false,
                        errorCode = LocalInferErrorCode.INVALID_REQUEST,
                        fallbackToRules = true,
                    ),
                )
            }
            if (BuildConfig.DEBUG && request.getBoolean(KEY_DEBUG_SIMULATE_CRASH, false)) {
                Process.killProcess(Process.myPid())
            }
            val token = request.getString(KEY_TOKEN).orEmpty()
            val deadline = request.getLong(KEY_DEADLINE)
            val parsed = try {
                require(request.getInt(KEY_PROTOCOL_VERSION) == PROTOCOL_VERSION && token.length == 36)
                require(deadline > 0L)
                val requestId = request.getString(KEY_REQUEST_ID).orEmpty()
                val taskTypeName = request.getString(KEY_TASK_TYPE).orEmpty()
                val taskType = LocalInferTaskType.entries.firstOrNull { it.name == taskTypeName }
                    ?: throw IllegalArgumentException("未知任务类型")
                val smeName = request.getString(KEY_SME_MODE).orEmpty().ifEmpty { SmeMode.DISABLED.name }
                val smeMode = SmeMode.entries.firstOrNull { it.name == smeName }
                    ?: throw IllegalArgumentException("未知 SME 模式")
                val fg = request.getBoolean(KEY_FOREGROUND_USER, false)
                val variant = request.getString(KEY_DIAGNOSTIC_VARIANT).orEmpty()
                val req = LocalInferRequest(
                    requestId = requestId,
                    taskType = taskType,
                    prompt = request.getString(KEY_PROMPT).orEmpty(),
                    grammar = InferGrammar.entries.first { it.digest == request.getString(KEY_GRAMMAR) },
                    ctxSize = request.getInt(KEY_CTX_SIZE, 2048),
                    threads = request.getInt(KEY_THREADS, 2),
                    maxTokens = request.getInt(KEY_MAX_TOKENS, 180),
                    cachePrompt = request.getBoolean(KEY_CACHE_PROMPT, true),
                    enableThinking = request.getBoolean(KEY_ENABLE_THINKING, false),
                    smeMode = smeMode,
                    prefixCacheBlockTokens = request.getInt(KEY_PREFIX_BLOCK_TOKENS, 768),
                    modelSha256 = request.getString(KEY_MODEL_SHA256).orEmpty(),
                    foregroundUserInitiated = fg,
                    diagnosticBackendVariant = variant,
                )
                val thermalName = request.getString(KEY_THERMAL_LEVEL).orEmpty().ifEmpty { ThermalLevel.UNKNOWN.name }
                val thermalLevel = ThermalLevel.entries.firstOrNull { it.name == thermalName } ?: ThermalLevel.UNKNOWN
                val rawBattery = request.getInt(KEY_BATTERY_PCT, BATTERY_UNKNOWN_SENTINEL)
                val clientSnapshot = InferDeviceGateSnapshot(
                    thermalLevel = thermalLevel,
                    powerSaverEnabled = request.getBoolean(KEY_POWER_SAVER, false),
                    charging = request.getBoolean(KEY_CHARGING, false),
                    batteryPercent = if (rawBattery == BATTERY_UNKNOWN_SENTINEL) null else rawBattery,
                    voiceOrRecordingActive = request.getBoolean(KEY_VOICE_ACTIVE, false),
                    musicPlaying = request.getBoolean(KEY_MUSIC_PLAYING, false),
                )
                val snapshot = mergeGateSnapshots(clientSnapshot, readLiveInferGateSnapshot())
                Triple(req, snapshot, fg)
            } catch (_: Exception) {
                return responseToBundle(
                    LocalInferResponse(
                        requestId = request.getString(KEY_REQUEST_ID).orEmpty(),
                        ok = false,
                        errorCode = LocalInferErrorCode.INVALID_REQUEST,
                        fallbackToRules = true,
                    ),
                )
            }

            val (req, snapshot, fg) = parsed
            fun reply(r: LocalInferResponse) = responseToBundle(r).apply {
                putString(KEY_TOKEN, token)
                putInt(KEY_PROTOCOL_VERSION, PROTOCOL_VERSION)
            }
            if (deadline <= SystemClock.elapsedRealtime()) return reply(req.failure(LocalInferErrorCode.TIMEOUT))
            val timeout = idleScheduler.schedule({ controller.cancelAll(token) },
                (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            val response = try { controller.dispatch(
                callingUid = callingUid,
                request = req,
                deviceSnapshot = snapshot,
                nowMs = SystemClock.elapsedRealtime(),
                foregroundUserInitiated = fg,
                token = token,
                expired = { SystemClock.elapsedRealtime() >= deadline },
            ) } finally { timeout.cancel(false) }
            scheduleIdleCheck()
            return reply(response)
        }

        override fun cancelRequest(token: String?) {
            requireSameUidOrThrow()
            if (token?.length == 36) controller.cancelAll(token)
        }

        override fun cancelAll() {
            requireSameUidOrThrow()
            controller.cancelAll()
        }

        override fun unloadModel(): Bundle {
            requireSameUidOrThrow()
            val unloaded = controller.unloadNow()
            return Bundle().apply {
                putBoolean(KEY_UNLOADED, unloaded)
                putString(KEY_STATE, controller.state.name)
                putInt(KEY_SERVICE_PID, Process.myPid())
            }
        }

        override fun recycleIdleProcess(): Bundle {
            requireSameUidOrThrow()
            val recycled = controller.prepareRecycle()
            if (recycled) {
                pendingProcessExit = true
                synchronized(schedulerLock) {
                    idleFuture?.cancel(false)
                    idleFuture = null
                    if (!idleScheduler.isShutdown) {
                        idleScheduler.schedule({
                            stopSelf()
                            Process.killProcess(Process.myPid())
                        }, 80L, TimeUnit.MILLISECONDS)
                    }
                }
            }
            return Bundle().apply {
                putBoolean(KEY_RECYCLED, recycled)
                putString(KEY_STATE, controller.state.name)
                putInt(KEY_SERVICE_PID, Process.myPid())
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        serviceIdleTimeoutMs = if (BuildConfig.DEBUG && intent != null && intent.hasExtra(EXTRA_DEBUG_IDLE_TIMEOUT_MS)) {
            intent.getLongExtra(EXTRA_DEBUG_IDLE_TIMEOUT_MS, DEFAULT_IDLE_TIMEOUT_MS).coerceIn(500L, 120_000L)
        } else {
            DEFAULT_IDLE_TIMEOUT_MS
        }
        return binder
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            synchronized(schedulerLock) {
                if (!idleScheduler.isShutdown) idleScheduler.execute { if (controller.unloadNow()) stopSelf() }
            }
        }
    }

    override fun onDestroy() {
        synchronized(schedulerLock) {
            idleFuture?.cancel(false)
            idleFuture = null
        }
        idleScheduler.shutdownNow()
        controller.close()
        super.onDestroy()
        if (pendingProcessExit) {
            // 客户端 unbindService 可能早于 80ms 触发 onDestroy，须在此保证旧 :infer 进程真正退出。
            Process.killProcess(Process.myPid())
        }
    }
}