package com.hourchord.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

internal const val VOICE_SAMPLE_RATE = 16_000
internal const val VAD_WINDOW_SIZE = 512
internal const val SENSE_VOICE_MODEL_ASSET = "voice/sense-voice/model.int8.onnx"
internal const val SENSE_VOICE_TOKENS_ASSET = "voice/sense-voice/tokens.txt"
internal const val SILERO_VAD_MODEL_ASSET = "voice/silero_vad.int8.onnx"

internal const val VOICE_LANGUAGE_OPTION = "voice.language"
internal const val VOICE_AUTO_SEND_OPTION = "voice.auto_send"

private const val MAX_DIRECT_DECODE_SECONDS = 25
private const val MAX_HOLD_RECORD_SECONDS = 60
private const val MIN_VALID_SPEECH_MS = 220L

internal enum class VoiceLanguageMode(
    val optionValue: String,
    val sherpaLanguage: String,
    val label: String,
    val detail: String,
) {
    ZH_PRIMARY(
        optionValue = "zh",
        sherpaLanguage = "zh",
        label = "中文优先",
        detail = "中文短句与中英夹杂更稳，减少误判其他语种",
    ),
    AUTO_MULTI(
        optionValue = "auto",
        sherpaLanguage = "",
        label = "多语种自动",
        detail = "自动识别中、英、粤、日、韩语",
    );

    companion object {
        fun fromOption(value: String): VoiceLanguageMode =
            entries.firstOrNull { it.optionValue == value } ?: ZH_PRIMARY
    }
}

internal fun Snapshot.voiceLanguageMode(): VoiceLanguageMode =
    VoiceLanguageMode.fromOption(option(VOICE_LANGUAGE_OPTION))

internal fun Snapshot.voiceAutoSendEnabled(): Boolean =
    option(VOICE_AUTO_SEND_OPTION) != "off"

private val senseVoiceMetaTagRegex = Regex("<\\|[^|<>]+\\|>")
private val multiSpaceRegex = Regex("[ \\t]+")
private val meaningfulCharRegex = Regex("[\\p{L}\\p{N}\\u4E00-\\u9FFF]")

/** 清洗 SenseVoice 输出中可能残留的元标签（如 `<|zh|>`）与多余空白，保留中英文标点。 */
internal fun cleanSenseVoiceText(raw: String): String =
    senseVoiceMetaTagRegex.replace(raw, " ")
        .replace('\r', ' ')
        .replace('\n', ' ')
        .let { multiSpaceRegex.replace(it, " ") }
        .trim()

/** 过滤仅含孤立标点或纯符号的底噪幻觉（如 "."、"。"），要求至少包含有效文字或数字。 */
internal fun sanitizeRecognizedSpeech(raw: String): String {
    val cleaned = cleanSenseVoiceText(raw)
    if (cleaned.isEmpty()) return ""
    return if (meaningfulCharRegex.containsMatchIn(cleaned)) cleaned else ""
}

/** 判断相邻两段文本衔接处是否需要补一个空格（仅英文/数字相邻时补空格，中文与标点直接相连）。 */
internal fun needsJoinSpace(left: String, right: String): Boolean {
    if (left.isEmpty() || right.isEmpty()) return false
    val last = left.last()
    val first = right.first()
    val leftAsciiWord = last in 'A'..'Z' || last in 'a'..'z' || last in '0'..'9'
    val rightAsciiWord = first in 'A'..'Z' || first in 'a'..'z' || first in '0'..'9'
    return leftAsciiWord && rightAsciiWord
}

/** 将多段分句识别结果自然拼接，保留标点且不引入多余中文空格。 */
internal fun joinSpeechSegments(segments: List<String>): String {
    val result = StringBuilder()
    segments.forEach { seg ->
        val clean = sanitizeRecognizedSpeech(seg)
        if (clean.isEmpty()) return@forEach
        if (result.isNotEmpty() && needsJoinSpace(result.toString(), clean)) {
            result.append(' ')
        }
        result.append(clean)
    }
    return result.toString()
}

/** 将语音转写结果直接拼接入输入框草稿前缀，支持预览或填入不重复叠加。 */
internal fun mergeVoiceDraft(
    prefix: String,
    spoken: String,
    maxChars: Int = CHAT_TEXT_MAX_CHARS,
): String {
    val cleanSpoken = sanitizeRecognizedSpeech(spoken)
    if (cleanSpoken.isEmpty()) return prefix.take(maxChars)
    if (prefix.isEmpty()) return cleanSpoken.take(maxChars)
    val separator = if (prefix.last().isWhitespace() || !needsJoinSpace(prefix, cleanSpoken)) "" else " "
    return (prefix + separator + cleanSpoken).take(maxChars)
}

/** 将 16-bit PCM 短整型采样归一化到 sherpa-onnx 所需的 [-1.0f, 1.0f] 浮点数组。 */
internal fun pcm16ToFloatSamples(pcm: ShortArray, count: Int): FloatArray {
    val safeCount = count.coerceIn(0, pcm.size)
    val out = FloatArray(safeCount)
    for (i in 0 until safeCount) {
        out[i] = pcm[i] / 32768.0f
    }
    return out
}

/** 计算归一化波形的 RMS 能量。 */
internal fun rmsLevel(samples: FloatArray, start: Int = 0, end: Int = samples.size): Float {
    val safeStart = start.coerceIn(0, samples.size)
    val safeEnd = end.coerceIn(safeStart, samples.size)
    val len = safeEnd - safeStart
    if (len <= 0) return 0f
    var sum = 0.0
    for (i in safeStart until safeEnd) {
        val v = samples[i].toDouble()
        sum += v * v
    }
    return sqrt(sum / len).toFloat()
}

/** 去除麦克风硬件采集带来的直流偏移（DC Offset），提升静音检测与声学特征稳定性。 */
internal fun removeDcOffset(samples: FloatArray): FloatArray {
    if (samples.isEmpty()) return samples
    var sum = 0.0
    for (s in samples) sum += s
    val mean = (sum / samples.size).toFloat()
    if (abs(mean) < 1e-5f) return samples.copyOf()
    val out = FloatArray(samples.size)
    for (i in samples.indices) {
        out[i] = (samples[i] - mean).coerceIn(-1f, 1f)
    }
    return out
}

/**
 * 自适应裁剪首尾长静音段并保留前后 padMs 缓冲：
 * 以 20ms 帧能量估计环境底噪地板，既兼容国产机型极轻声拾音，又不切掉字头爆破音与句尾轻音。
 */
internal fun trimLeadingTrailingSilence(
    samples: FloatArray,
    sampleRate: Int = VOICE_SAMPLE_RATE,
    padMs: Int = 180,
): FloatArray {
    val frameSize = (sampleRate / 50).coerceAtLeast(160) // 20ms
    if (samples.size <= frameSize * 2) return samples
    val frameCount = samples.size / frameSize
    if (frameCount <= 2) return samples

    val energies = FloatArray(frameCount)
    var maxEnergy = 0f
    for (f in 0 until frameCount) {
        val e = rmsLevel(samples, f * frameSize, (f + 1) * frameSize)
        energies[f] = e
        if (e > maxEnergy) maxEnergy = e
    }
    if (maxEnergy < 0.0012f) return samples

    val sorted = energies.copyOf().apply { sort() }
    val noiseFloor = sorted[(frameCount * 0.2f).toInt().coerceIn(0, frameCount - 1)]
    val threshold = maxOf(0.0022f, noiseFloor * 2.1f, maxEnergy * 0.12f).coerceAtMost(maxEnergy * 0.65f)

    var firstActive = -1
    var lastActive = -1
    for (f in 0 until frameCount) {
        if (energies[f] >= threshold) {
            if (firstActive < 0) firstActive = f
            lastActive = f
        }
    }
    if (firstActive < 0 || lastActive < firstActive) return samples

    val padSamples = (sampleRate.toLong() * padMs / 1000L).toInt()
    val startIdx = (firstActive * frameSize - padSamples).coerceAtLeast(0)
    val endIdx = ((lastActive + 1) * frameSize + padSamples).coerceAtMost(samples.size)
    return if (startIdx == 0 && endIdx == samples.size) samples else samples.copyOfRange(startIdx, endIdx)
}

/**
 * 语音活跃段自动增益归一化：
 * 将偏轻拾音温和拉升至标准响度（目标活跃 RMS ~0.14），兼顾峰值防削波；纯静音不盲目放大。
 */
internal fun normalizeSpeechAudio(
    samples: FloatArray,
    sampleRate: Int = VOICE_SAMPLE_RATE,
    targetRms: Float = 0.14f,
    maxGain: Float = 14.0f,
    ceiling: Float = 0.92f,
): FloatArray {
    if (samples.isEmpty()) return samples
    val frameSize = (sampleRate / 50).coerceAtLeast(160)
    var peak = 0f
    for (s in samples) {
        val a = abs(s)
        if (a > peak) peak = a
    }
    if (peak < 0.0025f) return samples

    val frameCount = (samples.size / frameSize).coerceAtLeast(1)
    val energies = FloatArray(frameCount) { idx ->
        val start = idx * frameSize
        val end = minOf(samples.size, start + frameSize)
        rmsLevel(samples, start, end)
    }
    energies.sort()
    val topStart = (frameCount * 0.7f).toInt().coerceIn(0, frameCount - 1)
    var activeSum = 0.0
    var activeCount = 0
    for (i in topStart until frameCount) {
        activeSum += energies[i]
        activeCount++
    }
    val activeRms = if (activeCount > 0) (activeSum / activeCount).toFloat() else rmsLevel(samples)
    if (activeRms < 0.0012f) return samples

    val desiredGain = (targetRms / activeRms).coerceIn(1.0f, maxGain)
    val peakCapGain = ceiling / peak
    val gain = minOf(desiredGain, peakCapGain)
    if (gain <= 1.03f) return samples

    val out = FloatArray(samples.size)
    for (i in samples.indices) {
        out[i] = (samples[i] * gain).coerceIn(-0.98f, 0.98f)
    }
    return out
}

/**
 * 完整录音前处理管线：直流去除 -> 有效语音能量校验 -> 首尾静音修剪 -> 自动增益归一化。
 * 若整段仅为纯静音或过短误触则返回 null。
 */
internal fun preprocessRecordedSpeech(
    raw: FloatArray,
    sampleRate: Int = VOICE_SAMPLE_RATE,
): FloatArray? {
    val minSamples = (sampleRate * 0.16f).toInt()
    if (raw.size < minSamples) return null
    val centered = removeDcOffset(raw)
    var peak = 0f
    for (s in centered) {
        val a = abs(s)
        if (a > peak) peak = a
    }
    val frameSize = (sampleRate / 50).coerceAtLeast(160)
    var maxFrameRms = 0f
    var offset = 0
    while (offset < centered.size) {
        val end = minOf(centered.size, offset + frameSize)
        val e = rmsLevel(centered, offset, end)
        if (e > maxFrameRms) maxFrameRms = e
        offset = end
    }
    // 仅当整段连极轻微人声起伏都不存在时才判为静音
    if (peak < 0.003f && maxFrameRms < 0.0012f) return null
    val trimmed = trimLeadingTrailingSilence(centered, sampleRate = sampleRate, padMs = 180)
    return normalizeSpeechAudio(trimmed, sampleRate = sampleRate)
}

/** 将麦克风实时 RMS 映射为 [0f, 1f] 的视觉声波强度，轻声说话也有柔和明显的柱状律动。 */
internal fun normalizeAmplitudeForMeter(rms: Float): Float {
    if (rms <= 0.0015f) return 0f
    val db = (20.0 * ln(rms.toDouble()) / ln(10.0)).toFloat() // 约 -56 dB .. 0 dB
    val linear = ((db + 52f) / 40f).coerceIn(0f, 1f)
    return linear.toDouble().pow(0.82).toFloat().coerceIn(0f, 1f)
}

/**
 * 进程级内置开源离线语音推理引擎（sherpa-onnx + SenseVoiceSmall int8 + Silero VAD）。
 * - 拆分 recognizerLock 与 vadLock，零争用；
 * - 支持语言模式（中文优先 zh / 多语种自动 auto）按需热切；
 * - 短于 25 秒的按住说话直接整句高精度解码，长语音使用宽松 Silero VAD 分段拼接。
 */
internal fun shouldReleaseOfflineVoice(level: Int): Boolean =
    level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
        level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
        level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN

internal object LocalSenseVoiceEngine {
    private class LoadedRecognizer(
        val language: String,
        val recognizer: OfflineRecognizer,
    )

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cleanup: Job? = null
    private val trimGeneration = java.util.concurrent.atomic.AtomicLong()

    @Synchronized
    fun onUiVisibilityChanged(visible: Boolean) {
        cleanup?.cancel()
        cleanup = if (visible) null else cleanupScope.launch {
            delay(60_000L)
            releaseNativeResources("background")
        }
    }

    // RUNNING_LOW / CRITICAL 的值小于 UI_HIDDEN。系统资源回收不能被回前台取消。
    @Synchronized
    fun onTrimMemory(level: Int): Job? {
        if (!shouldReleaseOfflineVoice(level)) return null
        trimGeneration.incrementAndGet()
        cleanup?.cancel()
        cleanup = null
        return cleanupScope.launch { releaseNativeResources("trim=$level") }
    }

    private fun releaseNativeResources(reason: String) {
        fun release(action: () -> Unit): String =
            runCatching { action() }.fold({ "released" }, { "failed" })
        val recognizerResult = synchronized(recognizerLock) {
            val old = activeRecognizer
            activeRecognizer = null
            if (old == null) "idle" else release { old.recognizer.release() }
        }
        val vadResult = synchronized(vadLock) {
            val old = vad
            vad = null
            if (old == null) "idle" else release { old.release() }
        }
        android.util.Log.i("HourchordVoice", "$reason recognizer=$recognizerResult vad=$vadResult")
    }

    private val recognizerLock = Any()
    private val vadLock = Any()
    @Volatile
    private var activeRecognizer: LoadedRecognizer? = null
    private val preloadingLanguage = AtomicReference<String?>(null)
    private var vad: Vad? = null
    @Volatile
    private var assetReadyCache: Boolean? = null

    fun isModelAssetPresent(context: Context): Boolean {
        assetReadyCache?.let { return it }
        val ready = runCatching {
            val assets = context.applicationContext.assets
            assets.openFd(SENSE_VOICE_MODEL_ASSET).close()
            assets.open(SENSE_VOICE_TOKENS_ASSET).close()
            assets.openFd(SILERO_VAD_MODEL_ASSET).close()
            true
        }.getOrElse {
            runCatching {
                val assets = context.applicationContext.assets
                assets.open(SENSE_VOICE_MODEL_ASSET).close()
                assets.open(SENSE_VOICE_TOKENS_ASSET).close()
                assets.open(SILERO_VAD_MODEL_ASSET).close()
                true
            }.getOrDefault(false)
        }
        assetReadyCache = ready
        return ready
    }

    /** 完全无锁检查，供主线程安全查询，绝不等待后台模型加载锁。 */
    fun isLoadedFor(mode: VoiceLanguageMode): Boolean =
        activeRecognizer?.language == mode.sherpaLanguage

    fun ensureRecognizer(context: Context, mode: VoiceLanguageMode): Result<Unit> = runCatching {
        val assets = context.applicationContext.assets
        synchronized(recognizerLock) {
            if (activeRecognizer?.language == mode.sherpaLanguage) return@synchronized
            val old = activeRecognizer
            activeRecognizer = null
            runCatching { old?.recognizer?.release() }
            val cores = Runtime.getRuntime().availableProcessors()
            val threads = (cores / 2).coerceIn(2, 4)
            val config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = VOICE_SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = SENSE_VOICE_MODEL_ASSET,
                        language = mode.sherpaLanguage,
                        useInverseTextNormalization = true,
                    ),
                    tokens = SENSE_VOICE_TOKENS_ASSET,
                    numThreads = threads,
                    debug = false,
                    provider = "cpu",
                ),
                decodingMethod = "greedy_search",
            )
            val created = OfflineRecognizer(assets, config)
            activeRecognizer = LoadedRecognizer(mode.sherpaLanguage, created)
        }
    }

    private fun ensureVad(context: Context): Result<Unit> = runCatching {
        val assets = context.applicationContext.assets
        synchronized(vadLock) {
            if (vad != null) return@synchronized
            val vadConfig = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = SILERO_VAD_MODEL_ASSET,
                    threshold = 0.35f,
                    minSilenceDuration = 0.45f,
                    minSpeechDuration = 0.15f,
                    windowSize = VAD_WINDOW_SIZE,
                    maxSpeechDuration = 22.0f,
                ),
                sampleRate = VOICE_SAMPLE_RATE,
                numThreads = 1,
                provider = "cpu",
                debug = false,
            )
            vad = Vad(assets, vadConfig)
        }
    }

    fun preloadAsync(context: Context, scope: CoroutineScope, mode: VoiceLanguageMode) {
        if (isLoadedFor(mode)) return
        val generation = trimGeneration.get()
        if (!preloadingLanguage.compareAndSet(null, mode.sherpaLanguage)) return
        scope.launch(Dispatchers.IO) {
            val before = Process.getThreadPriority(Process.myTid())
            try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                if (isModelAssetPresent(context)) synchronized(recognizerLock) {
                    if (generation == trimGeneration.get()) ensureRecognizer(context, mode)
                }
            } finally {
                runCatching { Process.setThreadPriority(before) }
            }
        }.invokeOnCompletion { preloadingLanguage.compareAndSet(mode.sherpaLanguage, null) }
    }

    private fun decodeSingleChunk(rec: OfflineRecognizer, samples: FloatArray, sampleRate: Int): String {
        val stream = rec.createStream()
        return try {
            stream.acceptWaveform(samples, sampleRate)
            rec.decode(stream)
            sanitizeRecognizedSpeech(rec.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    /**
     * 高精度离线解码入口：
     * - ≤ 25 秒语音直接整句推理，保持上下文与标点完整，不因 VAD 误杀轻声短词；
     * - > 25 秒长语音先用宽松 Silero VAD 切分再逐段拼接，兼顾超长听写稳定性。
     */
    fun decodeUtterance(
        context: Context,
        samples: FloatArray,
        mode: VoiceLanguageMode,
        sampleRate: Int = VOICE_SAMPLE_RATE,
    ): Result<String> {
        if (samples.isEmpty()) return Result.success("")
        return runCatching {
            val directLimit = sampleRate * MAX_DIRECT_DECODE_SECONDS
            if (samples.size <= directLimit) {
                synchronized(recognizerLock) {
                    ensureRecognizer(context, mode).getOrThrow()
                    decodeSingleChunk(checkNotNull(activeRecognizer).recognizer, samples, sampleRate)
                }
            } else {
                val segments = splitLongAudioWithVad(context, samples, sampleRate)
                val parts = mutableListOf<String>()
                synchronized(recognizerLock) {
                    ensureRecognizer(context, mode).getOrThrow()
                    val rec = checkNotNull(activeRecognizer).recognizer
                    for (seg in segments) {
                        val text = decodeSingleChunk(rec, seg, sampleRate)
                        if (text.isNotEmpty()) parts.add(text)
                    }
                }
                joinSpeechSegments(parts)
            }
        }
    }

    private fun splitLongAudioWithVad(context: Context, samples: FloatArray, sampleRate: Int): List<FloatArray> {
        if (ensureVad(context).isSuccess) {
            val segments = synchronized(vadLock) {
                val engine = vad ?: return@synchronized emptyList<FloatArray>()
                engine.reset()
                val collected = mutableListOf<FloatArray>()
                var idx = 0
                while (idx < samples.size) {
                    val end = minOf(samples.size, idx + VAD_WINDOW_SIZE)
                    val chunk = if (end - idx == VAD_WINDOW_SIZE) {
                        samples.copyOfRange(idx, end)
                    } else {
                        FloatArray(VAD_WINDOW_SIZE).also { padded ->
                            System.arraycopy(samples, idx, padded, 0, end - idx)
                        }
                    }
                    engine.acceptWaveform(chunk)
                    while (!engine.empty()) {
                        val seg = engine.front()
                        if (seg.samples.isNotEmpty()) collected.add(seg.samples)
                        engine.pop()
                    }
                    idx = end
                }
                engine.flush()
                while (!engine.empty()) {
                    val seg = engine.front()
                    if (seg.samples.isNotEmpty()) collected.add(seg.samples)
                    engine.pop()
                }
                engine.reset()
                collected
            }
            if (segments.isNotEmpty()) return segments
        }
        // VAD 兜底：按 20 秒固定窗口切分
        val chunkLen = sampleRate * 20
        val fallback = mutableListOf<FloatArray>()
        var start = 0
        while (start < samples.size) {
            val end = minOf(samples.size, start + chunkLen)
            fallback.add(samples.copyOfRange(start, end))
            start = end
        }
        return fallback
    }
}

/**
 * 零延迟「按住说话」离线语音控制器（参考 Today）：
 * 1. 按下瞬间优先启动原生 MIC 采集 16kHz PCM（不等模型初始化，0 延迟绝不吞字头）；
 * 2. 录音期间以 ~20fps 输出平滑 RMS 声波强度供胶囊动态渲染；
 * 3. 上滑取消直接丢弃缓冲，0 解码零干扰；
 * 4. 松手后立即执行音频前处理（去直流 + 修剪静音 + 自动增益）并整句高精度离线解码。
 */
internal class HoldToTalkVoiceRecorder(
    context: Context,
    private val onPhase: (VoicePhase) -> Unit,
    private val onAmplitude: (Float) -> Unit,
    private val onFinished: (finalText: String, insertOnly: Boolean, notice: String?, permissionDenied: Boolean) -> Unit,
    private val onFallbackSystem: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val recording = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    @Volatile
    private var insertOnlyRequested = false
    @Volatile
    private var startedAtMillis = 0L
    private var activeJob: Job? = null

    fun isAvailable(): Boolean = LocalSenseVoiceEngine.isModelAssetPresent(appContext)

    fun isActive(): Boolean = activeJob?.isActive == true

    fun preload(mode: VoiceLanguageMode) {
        LocalSenseVoiceEngine.preloadAsync(appContext, scope, mode)
    }

    fun startRecording(mode: VoiceLanguageMode) {
        if (activeJob?.isActive == true) return
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            postMain { onFinished("", false, "缺少麦克风权限，请在系统设置中授权后重试。", true) }
            return
        }
        cancelled.set(false)
        insertOnlyRequested = false
        recording.set(true)
        startedAtMillis = System.currentTimeMillis()
        postMain {
            onAmplitude(0f)
            onPhase(VoicePhase.LISTENING)
        }

        // 并行确保模型预热，绝不阻塞 AudioRecord 立即开录
        LocalSenseVoiceEngine.preloadAsync(appContext, scope, mode)

        activeJob = scope.launch(Dispatchers.IO) {
            val recorder = createAudioRecord()
            if (recorder == null) {
                recording.set(false)
                postMain {
                    onAmplitude(0f)
                    onPhase(VoicePhase.IDLE)
                    onFinished("", false, "无法打开麦克风录音，请检查权限或其他应用是否占用麦克风。", false)
                }
                return@launch
            }

            val captured = FloatRingList(maxSamples = VOICE_SAMPLE_RATE * MAX_HOLD_RECORD_SECONDS)
            var smoothedMeter = 0f
            var lastMeterEmit = 0L

            try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                recorder.startRecording()
                if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    error("麦克风录音未能启动")
                }
                val pcmBuffer = ShortArray(VAD_WINDOW_SIZE)
                while (recording.get() && !cancelled.get()) {
                    val read = recorder.read(pcmBuffer, 0, pcmBuffer.size)
                    if (read <= 0) {
                        if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE) {
                            break
                        }
                        continue
                    }
                    val floats = pcm16ToFloatSamples(pcmBuffer, read)
                    captured.append(floats)

                    val now = System.currentTimeMillis()
                    if (now - lastMeterEmit >= 48L) {
                        lastMeterEmit = now
                        val targetLevel = normalizeAmplitudeForMeter(rmsLevel(floats))
                        smoothedMeter = if (targetLevel > smoothedMeter) {
                            smoothedMeter * 0.35f + targetLevel * 0.65f
                        } else {
                            smoothedMeter * 0.62f + targetLevel * 0.38f
                        }
                        val emit = smoothedMeter
                        postMain { onAmplitude(emit) }
                    }
                    if (captured.size >= VOICE_SAMPLE_RATE * MAX_HOLD_RECORD_SECONDS) {
                        recording.set(false)
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (!cancelled.get()) {
                    recording.set(false)
                    releaseRecorder(recorder)
                    postMain {
                        onAmplitude(0f)
                        onPhase(VoicePhase.IDLE)
                        onFinished("", false, "麦克风录音异常，请检查其他应用是否占用录音设备。", false)
                    }
                    return@launch
                }
            } finally {
                releaseRecorder(recorder)
            }

            if (cancelled.get()) {
                postMain {
                    onAmplitude(0f)
                    onPhase(VoicePhase.IDLE)
                }
                return@launch
            }

            val elapsedMs = System.currentTimeMillis() - startedAtMillis
            val rawSamples = captured.toArray()
            if (elapsedMs < MIN_VALID_SPEECH_MS || rawSamples.size < VOICE_SAMPLE_RATE / 6) {
                postMain {
                    onAmplitude(0f)
                    onPhase(VoicePhase.IDLE)
                    onFinished("", false, "说话时间太短，请按住说完再松手。", false)
                }
                return@launch
            }

            postMain {
                onAmplitude(0f)
                onPhase(VoicePhase.PROCESSING)
            }

            val processed = withContext(Dispatchers.Default) {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                preprocessRecordedSpeech(rawSamples, VOICE_SAMPLE_RATE)
            }
            if (cancelled.get()) {
                postMain { onPhase(VoicePhase.IDLE) }
                return@launch
            }
            if (processed == null) {
                postMain {
                    onPhase(VoicePhase.IDLE)
                    onFinished("", false, "未检测到有效人声，请靠近麦克风重试。", false)
                }
                return@launch
            }

            val decodeResult = withContext(Dispatchers.Default) {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                LocalSenseVoiceEngine.decodeUtterance(appContext, processed, mode, VOICE_SAMPLE_RATE)
            }
            if (cancelled.get()) {
                postMain { onPhase(VoicePhase.IDLE) }
                return@launch
            }

            val insertOnly = insertOnlyRequested
            decodeResult.onSuccess { text ->
                postMain {
                    onPhase(VoicePhase.IDLE)
                    if (text.isNotEmpty()) {
                        onFinished(text, insertOnly, null, false)
                    } else {
                        onFinished("", insertOnly, "未识别到清晰语音，请再试一次。", false)
                    }
                }
            }.onFailure {
                postMain {
                    onPhase(VoicePhase.IDLE)
                    onFallbackSystem()
                }
            }
        }
    }

    fun finishRecording(insertOnly: Boolean = false) {
        insertOnlyRequested = insertOnly
        if (!recording.compareAndSet(true, false)) return
        postMain {
            onAmplitude(0f)
            onPhase(VoicePhase.PROCESSING)
        }
    }

    fun cancel() {
        cancelled.set(true)
        recording.set(false)
        activeJob?.cancel()
        activeJob = null
        postMain {
            onAmplitude(0f)
            onPhase(VoicePhase.IDLE)
        }
    }

    fun release() {
        cancel()
    }

    private fun createAudioRecord(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            VOICE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return null
        val bufferSize = maxOf(minBuf * 4, VOICE_SAMPLE_RATE * 2 * 2)
        // 优先使用原生 MIC，避免部分 OEM 机型在 VOICE_RECOGNITION 音源下过度压低近场拾音电平
        val sources = intArrayOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_RECOGNITION)
        for (source in sources) {
            val candidate = runCatching {
                @Suppress("MissingPermission")
                AudioRecord(
                    source,
                    VOICE_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun releaseRecorder(recorder: AudioRecord) {
        runCatching {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        }
        runCatching { recorder.release() }
    }

    private fun postMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block()
        else mainHandler.post(block)
    }
}

/** 固定容量浮点采样缓冲，超过容量时保留最新一段，避免长录音无限增长内存。 */
private class FloatRingList(private val maxSamples: Int) {
    private var data = FloatArray(minOf(maxSamples, VOICE_SAMPLE_RATE * 4))
    var size: Int = 0
        private set

    fun append(chunk: FloatArray) {
        if (chunk.isEmpty()) return
        if (chunk.size >= maxSamples) {
            if (data.size < maxSamples) data = FloatArray(maxSamples)
            System.arraycopy(chunk, chunk.size - maxSamples, data, 0, maxSamples)
            size = maxSamples
            return
        }
        val needed = size + chunk.size
        if (needed <= maxSamples) {
            if (needed > data.size) {
                val grown = minOf(maxSamples, maxOf(needed, data.size * 2))
                data = data.copyOf(grown)
            }
            System.arraycopy(chunk, 0, data, size, chunk.size)
            size = needed
        } else {
            val keep = maxSamples - chunk.size
            if (data.size < maxSamples) data = data.copyOf(maxSamples)
            if (keep > 0) {
                System.arraycopy(data, size - keep, data, 0, keep)
            }
            System.arraycopy(chunk, 0, data, keep, chunk.size)
            size = maxSamples
        }
    }

    fun toArray(): FloatArray = data.copyOf(size)
}
