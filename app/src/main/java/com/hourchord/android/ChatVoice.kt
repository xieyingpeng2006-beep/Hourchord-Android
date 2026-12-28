package com.hourchord.android

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.net.toUri
import java.util.Locale

enum class VoicePhase {
    IDLE,
    LISTENING,
    PROCESSING,
}

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val partialText: String = "",
    val notice: String? = null,
    val permissionDenied: Boolean = false,
)

data class SystemVoiceCapabilities(
    val hasBuiltInOfflineStt: Boolean = false,
    val hasOnDeviceStt: Boolean,
    val hasServiceStt: Boolean,
    val hasIntentStt: Boolean,
    val hasSystemTts: Boolean,
) {
    val sttAvailable: Boolean get() = hasBuiltInOfflineStt || hasOnDeviceStt || hasServiceStt || hasIntentStt

    val sttLabel: String get() = when {
        hasBuiltInOfflineStt -> "内置开源离线模型 · SenseVoice（中/英/自动标点）"
        hasOnDeviceStt -> "系统本机离线语音输入"
        hasServiceStt -> "Android 系统语音输入"
        hasIntentStt -> "系统语音转文字面板"
        else -> "当前设备未安装可用语音输入引擎"
    }

    val ttsLabel: String get() = if (hasSystemTts) "Android 系统语音朗读已就绪" else "未检测到系统朗读引擎"
}

@Volatile
private var cachedVoiceCaps: SystemVoiceCapabilities? = null

/** 读取进程内已缓存的系统语音能力，避免切回「我的」页时在主线程重复 IPC。 */
fun peekCachedSystemVoiceCapabilities(): SystemVoiceCapabilities? = cachedVoiceCaps

/** 检测内置开源离线语音模型（SenseVoice）及 Android 系统原生语音输入（STT）/朗读（TTS）可用性。 */
fun detectSystemVoiceCapabilities(context: Context): SystemVoiceCapabilities {
    val appCtx = context.applicationContext
    val pm = appCtx.packageManager
    val builtInOffline = LocalSenseVoiceEngine.isModelAssetPresent(appCtx)
    val onDevice = Build.VERSION.SDK_INT >= 31 && runCatching {
        SpeechRecognizer.isOnDeviceRecognitionAvailable(appCtx)
    }.getOrDefault(false)
    val service = runCatching { SpeechRecognizer.isRecognitionAvailable(appCtx) }.getOrDefault(false)
    val intentStt = runCatching {
        buildSystemSpeechIntent().resolveActivity(pm) != null
    }.getOrDefault(false)
    val tts = runCatching {
        pm.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).isNotEmpty()
    }.getOrDefault(false)
    return SystemVoiceCapabilities(
        hasBuiltInOfflineStt = builtInOffline,
        hasOnDeviceStt = onDevice,
        hasServiceStt = service,
        hasIntentStt = intentStt,
        hasSystemTts = tts,
    ).also { cachedVoiceCaps = it }
}

/** 构造 Android 标准系统语音转文字弹层 Intent，用于在无后台 RecognitionService 的设备上兜底。 */
fun buildSystemSpeechIntent(prompt: String = "请说话，转写后可在输入框继续修改"): Intent =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
    }

/** 打开 Android 系统文字转语音（TTS）设置页，供用户切换系统语音包或语速。 */
fun openSystemTtsSettings(context: Context): Boolean = runCatching {
    val intent = Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}.isSuccess

private val speechCodeBlockRegex = Regex("```[\\s\\S]*?```")
private val speechMarkdownLinkRegex = Regex("\\[([^\\]]+)]\\(([^)]+)\\)")
private val speechMarkdownDecorRegex = Regex("[`*_~#>]+")
private val speechWhitespaceRegex = Regex("\\s+")
private val speechCjkRegex = Regex("[\\u4E00-\\u9FFF]")

/** 清洗回复文本中的常见 Markdown 标记，使系统语音朗读更自然。 */
internal fun cleanTextForSpeech(raw: String): String {
    val noCode = speechCodeBlockRegex.replace(raw, " 代码片段 ")
    val noLinks = speechMarkdownLinkRegex.replace(noCode, "$1")
    val noDecor = speechMarkdownDecorRegex.replace(noLinks, " ")
    return speechWhitespaceRegex.replace(noDecor, " ").trim()
}

/** 按正文主要语种选择系统朗读 Locale，不依赖任何第三方语言检测服务。 */
internal fun detectSpeechLocale(text: String): Locale =
    if (speechCjkRegex.containsMatchIn(text)) Locale.SIMPLIFIED_CHINESE else Locale.US

/** 将较长文本按自然句末标点切分为不超过 maxChars 的片段，避开 Android TTS 4000 字单次上限。 */
internal fun splitSpeechChunks(text: String, maxChars: Int = 1200): List<String> {
    val clean = text.trim()
    if (clean.isEmpty()) return emptyList()
    if (clean.length <= maxChars) return listOf(clean)
    val result = mutableListOf<String>()
    var start = 0
    val breaks = charArrayOf('。', '！', '？', '；', '\n', '.', '!', '?', ';', '，', ',')
    while (start < clean.length) {
        val hardEnd = (start + maxChars).coerceAtMost(clean.length)
        if (hardEnd == clean.length) {
            result.add(clean.substring(start).trim())
            break
        }
        val slice = clean.substring(start, hardEnd)
        val cut = slice.lastIndexOfAny(breaks)
        val end = if (cut >= maxChars / 3) start + cut + 1 else hardEnd
        val chunk = clean.substring(start, end).trim()
        if (chunk.isNotEmpty()) result.add(chunk)
        start = end
    }
    return result.filter { it.isNotEmpty() }
}

/** 将 Android SpeechRecognizer 错误码映射为面向用户的可读中文说明。 */
fun mapSpeechError(errorCode: Int): String = when (errorCode) {
    SpeechRecognizer.ERROR_AUDIO -> "麦克风录音异常，请检查其他应用是否占用录音设备。"
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "缺少麦克风权限，请在系统设置中授权后重试。"
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "系统语音服务网络连接异常，请检查网络或改用键盘输入。"
    SpeechRecognizer.ERROR_NO_MATCH -> "未识别到清晰语音，请靠近麦克风再试一次。"
    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "未检测到说话声音，已自动结束录音。"
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "系统语音服务正忙，请稍后再试。"
    SpeechRecognizer.ERROR_SERVER -> "系统语音识别服务暂不可用，请稍后重试或手动输入。"
    SpeechRecognizer.ERROR_CLIENT -> "语音输入已取消。"
    else -> "当前设备语音转写未完成（错误码 $errorCode），请改用键盘输入。"
}

/** 检查当前设备是否具备可用网络连接，用于发送远程模型前的离线拦截。 */
fun isNetworkConnected(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val active = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(active) ?: return false
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}.getOrDefault(true)

/** 打开本应用的系统权限设置页，用于权限被拒后的快速跳转。 */
fun openAppPermissionSettings(context: Context): Boolean = runCatching {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = "package:${context.packageName}".toUri()
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}.isSuccess

/**
 * 封装 Android 系统原生 TextToSpeech（不依赖任何大模型/云端供应商），
 * 用于朗读助手回复并在页面切出或重新触发时安全停止释放。
 */
class NativeSpeechReader(
    context: Context,
    private val onState: (speakingId: String?, error: String?) -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var initialized = false
    private var released = false
    private var activeId: String? = null
    private var pendingSpeak: Pair<String, String>? = null

    fun toggle(messageId: String, rawText: String) {
        if (released) return
        if (activeId == messageId) {
            stop()
            return
        }
        val clean = cleanTextForSpeech(rawText)
        if (clean.isEmpty()) {
            notifyState(null, "这条回复没有可朗读的文字内容。")
            return
        }
        activeId = messageId
        notifyState(messageId, null)
        val current = engine
        if (current != null && initialized) {
            speakNow(current, messageId, clean)
        } else {
            pendingSpeak = messageId to clean
            if (current == null) initEngine()
        }
    }

    private fun initEngine() {
        var created: TextToSpeech? = null
        created = runCatching {
            TextToSpeech(appContext) { status ->
                mainHandler.post {
                    if (released || engine !== created) return@post
                    if (status != TextToSpeech.SUCCESS) {
                        initialized = false
                        activeId = null
                        pendingSpeak = null
                        notifyState(null, "当前设备未启用可用的系统语音朗读引擎，可在系统设置中开启文字转语音。")
                        return@post
                    }
                    initialized = true
                    val target = pendingSpeak
                    pendingSpeak = null
                    if (target != null && activeId == target.first) {
                        speakNow(checkNotNull(created), target.first, target.second)
                    }
                }
            }
        }.getOrNull()
        if (created == null) {
            activeId = null
            pendingSpeak = null
            notifyState(null, "无法初始化 Android 系统语音朗读服务。")
            return
        }
        engine = created
    }

    private fun speakNow(tts: TextToSpeech, messageId: String, cleanText: String) {
        val locale = detectSpeechLocale(cleanText)
        val langResult = runCatching { tts.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            runCatching { tts.setLanguage(Locale.getDefault()) }
        }
        val chunks = splitSpeechChunks(cleanText)
        if (chunks.isEmpty()) {
            activeId = null
            notifyState(null, null)
            return
        }
        val lastUtteranceId = "$messageId:${chunks.lastIndex}"
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                if (utteranceId == lastUtteranceId) {
                    mainHandler.post {
                        if (activeId == messageId) {
                            activeId = null
                            notifyState(null, null)
                        }
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post {
                    if (activeId == messageId) {
                        activeId = null
                        notifyState(null, "系统语音朗读中断，请检查设备音量或系统文字转语音设置。")
                    }
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post {
                    if (activeId == messageId) {
                        activeId = null
                        notifyState(null, "系统语音朗读失败（错误码 $errorCode），可在系统设置中检查语音包。")
                    }
                }
            }
        })
        runCatching {
            tts.stop()
            chunks.forEachIndexed { idx, chunk ->
                val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val code = tts.speak(chunk, mode, null, "$messageId:$idx")
                if (code == TextToSpeech.ERROR) error("TTS speak error")
            }
        }.onFailure {
            activeId = null
            notifyState(null, "当前设备未能开始系统语音朗读，请检查系统文字转语音引擎。")
        }
    }

    fun stop() {
        pendingSpeak = null
        activeId = null
        runCatching { engine?.stop() }
        notifyState(null, null)
    }

    fun release() {
        released = true
        pendingSpeak = null
        activeId = null
        val current = engine
        engine = null
        initialized = false
        runCatching {
            current?.stop()
            current?.shutdown()
        }
    }

    private fun notifyState(speakingId: String?, error: String?) {
        mainHandler.post {
            if (!released) onState(speakingId, error)
        }
    }
}

/** 封装 Android 原生 SpeechRecognizer，不依赖任何大模型供应商，提供安全启停与实时中间结果。 */
class NativeVoiceInput(
    context: Context,
    private val onTranscript: (String) -> Unit,
    private val onState: (VoiceUiState) -> Unit,
) {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var active = false

    fun isServiceAvailable(): Boolean = runCatching {
        SpeechRecognizer.isRecognitionAvailable(appContext)
    }.getOrDefault(false)

    fun isOnDeviceAvailable(): Boolean = Build.VERSION.SDK_INT >= 31 && runCatching {
        SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
    }.getOrDefault(false)

    fun isIntentAvailable(): Boolean = runCatching {
        buildSystemSpeechIntent().resolveActivity(appContext.packageManager) != null
    }.getOrDefault(false)

    fun startListening(onDevice: Boolean = false) {
        if (active) {
            stopListening()
            return
        }
        if (!onDevice && !isServiceAvailable()) {
            onState(
                VoiceUiState(
                    phase = VoicePhase.IDLE,
                    notice = "当前设备未启用系统语音识别服务，请改用系统语音面板或键盘输入。",
                ),
            )
            return
        }
        release()
        val engine = runCatching {
            if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            else SpeechRecognizer.createSpeechRecognizer(appContext)
        }.getOrNull()
        if (engine == null) {
            onState(VoiceUiState(phase = VoicePhase.IDLE, notice = "未能初始化系统语音服务，请改用键盘输入。"))
            return
        }
        recognizer = engine
        active = true
        engine.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (recognizer !== engine || !active) return
                onState(VoiceUiState(phase = VoicePhase.LISTENING, partialText = "", notice = null))
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (recognizer === engine && active) onState(VoiceUiState(phase = VoicePhase.PROCESSING))
            }

            override fun onError(error: Int) {
                if (recognizer !== engine || !active) return
                active = false
                release()
                val denied = error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                val msg = if (error == SpeechRecognizer.ERROR_CLIENT) null else mapSpeechError(error)
                onState(VoiceUiState(phase = VoicePhase.IDLE, notice = msg, permissionDenied = denied))
            }

            override fun onResults(results: Bundle?) {
                if (recognizer !== engine || !active) return
                active = false
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                release()
                if (text.isNotEmpty()) {
                    onTranscript(text)
                    onState(VoiceUiState(phase = VoicePhase.IDLE))
                } else {
                    onState(VoiceUiState(phase = VoicePhase.IDLE, notice = "未识别到有效文字，请再试一次。"))
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (recognizer === engine && active && partial.isNotEmpty()) {
                    onState(VoiceUiState(phase = VoicePhase.LISTENING, partialText = partial))
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = buildSystemSpeechIntent()
        runCatching {
            onState(VoiceUiState(phase = VoicePhase.LISTENING))
            engine.startListening(intent)
        }.onFailure {
            active = false
            release()
            onState(VoiceUiState(phase = VoicePhase.IDLE, notice = "无法启动系统语音输入，请改用键盘输入。"))
        }
    }

    fun stopListening() {
        if (!active) return
        runCatching { recognizer?.stopListening() }
        onState(VoiceUiState(phase = VoicePhase.PROCESSING))
    }

    fun cancel() {
        active = false
        runCatching { recognizer?.cancel() }
        release()
        onState(VoiceUiState(phase = VoicePhase.IDLE))
    }

    fun release() {
        active = false
        val engine = recognizer
        recognizer = null
        runCatching { engine?.destroy() }
    }
}
