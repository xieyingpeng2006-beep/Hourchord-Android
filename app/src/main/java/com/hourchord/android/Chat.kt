package com.hourchord.android

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import java.io.ByteArrayOutputStream
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val CHAT_TIMESTAMP_MODE_OPTION = "chat.timestamp_mode"
internal const val CHAT_TIMESTAMP_GAP_MILLIS = 5L * 60_000L

internal enum class ChatTimestampMode(
    val optionValue: String,
    val label: String,
    val detail: String,
) {
    SMART(
        optionValue = "smart",
        label = "智能聚合（默认）",
        detail = "当前：间隔 5 分钟或跨自然日显示一次（如 今天 09:04、昨天 21:51），连续聊天更清爽",
    ),
    EVERY_TURN(
        optionValue = "every_turn",
        label = "每轮对话都显示",
        detail = "当前：每发出一轮消息都会在上方居中显示时间",
    );

    companion object {
        fun fromOption(value: String): ChatTimestampMode =
            entries.firstOrNull { it.optionValue == value } ?: SMART
    }
}

internal fun Snapshot.chatTimestampMode(): ChatTimestampMode =
    ChatTimestampMode.fromOption(option(CHAT_TIMESTAMP_MODE_OPTION))

private val timestamp = DateTimeFormatter.ofPattern("M月d日 HH:mm")
private val chatTimeHm = DateTimeFormatter.ofPattern("HH:mm")
fun formatTime(millis: Long): String = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(timestamp)

private fun DayOfWeek.toChineseShort(): String = when (this) {
    DayOfWeek.MONDAY -> "周一"
    DayOfWeek.TUESDAY -> "周二"
    DayOfWeek.WEDNESDAY -> "周三"
    DayOfWeek.THURSDAY -> "周四"
    DayOfWeek.FRIDAY -> "周五"
    DayOfWeek.SATURDAY -> "周六"
    DayOfWeek.SUNDAY -> "周日"
}

/**
 * 格式化对话轮次时间（参考 Today）：
 * - 当天：今天 HH:mm
 * - 昨天：昨天 HH:mm
 * - 同年其余日期：M月d日 周X HH:mm
 * - 跨年：yyyy年M月d日 周X HH:mm
 */
internal fun formatChatTurnTime(
    millis: Long,
    nowMillis: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val dt = Instant.ofEpochMilli(millis).atZone(zone)
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val msgDate = dt.toLocalDate()
    val hm = dt.format(chatTimeHm)
    return when {
        msgDate == today -> "今天 $hm"
        msgDate == today.minusDays(1) -> "昨天 $hm"
        msgDate.year == today.year -> "${msgDate.monthValue}月${msgDate.dayOfMonth}日 ${dt.dayOfWeek.toChineseShort()} $hm"
        else -> "${msgDate.year}年${msgDate.monthValue}月${msgDate.dayOfMonth}日 ${dt.dayOfWeek.toChineseShort()} $hm"
    }
}

private fun Entry.effectiveChatTimeMillis(): Long = if (updatedAt > 0L) updatedAt else createdAt

/**
 * 判断消息列表中指定下标是否应在上方居中显示对话时间：
 * - 仅在用户发起一轮对话起点（或独立图片起点）判定；
 * - EVERY_TURN：每轮均显示；
 * - SMART（默认）：首条必显示，其余在跨自然日或与上一条消息间隔 ≥ 5 分钟时显示。
 */
internal fun shouldShowTurnTimestamp(
    messages: List<Entry>,
    index: Int,
    mode: ChatTimestampMode = ChatTimestampMode.SMART,
    zone: ZoneId = ZoneId.systemDefault(),
): Boolean {
    if (index !in messages.indices) return false
    if (index == 0) return true
    val current = messages[index]
    val prev = messages[index - 1]
    val isTurnStart = when (current.tag) {
        in CHAT_MEDIA_MESSAGE_TAGS -> prev.tag !in CHAT_MEDIA_MESSAGE_TAGS || kotlin.math.abs(current.createdAt - prev.createdAt) > 2_000L
        "user", "user_remote" -> !(prev.tag in CHAT_MEDIA_MESSAGE_TAGS && kotlin.math.abs(current.createdAt - prev.createdAt) <= 2_000L)
        else -> false
    }
    if (!isTurnStart) return false
    if (mode == ChatTimestampMode.EVERY_TURN) return true
    val currentTs = current.effectiveChatTimeMillis()
    val prevTs = prev.effectiveChatTimeMillis()
    if (kotlin.math.abs(currentTs - prevTs) >= CHAT_TIMESTAMP_GAP_MILLIS) return true
    val currentDate = Instant.ofEpochMilli(currentTs).atZone(zone).toLocalDate()
    val prevDate = Instant.ofEpochMilli(prevTs).atZone(zone).toLocalDate()
    return currentDate != prevDate
}

internal enum class VoiceHoldGesture {
    SEND,
    CANCEL,
}

/** 判定按住说话手势当前处于松手发送/转写区还是上滑取消区。 */
internal fun resolveVoiceHoldGesture(dragY: Float, cancelThresholdPx: Float): VoiceHoldGesture =
    if (cancelThresholdPx > 0f && dragY <= -cancelThresholdPx) VoiceHoldGesture.CANCEL else VoiceHoldGesture.SEND

private enum class VoicePermissionModal {
    MIC_REQUEST,
    MIC_APP_DISABLED,
    MIC_SETTINGS,
    VOICE_SERVICE_CONSENT,
}

private enum class VoiceLaunchMode {
    SERVICE,
    INTENT,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController, exportArtifact: (String, ArtifactExportFormat) -> Unit) {
    val id = snapshot.option("active_session")
    val pinned = remember(snapshot, id) { snapshot.pinnedBrief(id) }
    val activeModel = remember(snapshot.options) { snapshot.activeModelProfile() }
    val voiceLangMode = remember(snapshot.options) { snapshot.voiceLanguageMode() }
    val voiceAutoSend = remember(snapshot.options) { snapshot.voiceAutoSendEnabled() }
    val timestampMode = remember(snapshot.options) { snapshot.chatTimestampMode() }
    var choosingModel by rememberSaveable { mutableStateOf(false) }
    val messages = remember(snapshot, id) { snapshot[Kind.MESSAGE].filter { it.parent == id }.asReversed() }
    val proposals = remember(snapshot, id) { groupProposalsByMessage(snapshot[Kind.PROPOSAL].filter { it.parent == id }) }
    val sending by model.sending.collectAsStateWithLifecycle()
    val motion by model.motion.collectAsStateWithLifecycle()
    val pendingTextChat by model.pendingTextChat.collectAsStateWithLifecycle()
    val pendingPrefillPrompt by model.pendingPrefillPrompt.collectAsStateWithLifecycle()
    val composerFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    var composerFocused by remember { mutableStateOf(false) }
    val target by model.chatTarget.collectAsStateWithLifecycle()
    val pendingVoiceChat by model.pendingVoiceChat.collectAsStateWithLifecycle()
    val replacedTurns = remember(snapshot.options, id) { snapshot.replacedChatTurns(id) }
    val headerOffset = if (replacedTurns.isNotEmpty()) 1 else 0
    val totalChatRows = headerOffset + messages.size + if (sending) 1 else 0
    val initialScrollIndex = remember(id) {
        val found = target?.let { t -> messages.indexOfFirst { it.id == t } } ?: -1
        when {
            found >= 0 -> found + headerOffset
            totalChatRows > 0 -> totalChatRows - 1
            else -> 0
        }
    }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initialScrollIndex)
    val nowMillis by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(60_000L)
            value = System.currentTimeMillis()
        }
    }

    var draft by rememberSaveable(id) { mutableStateOf(snapshot.option("draft.$id")) }
    var draftFile by rememberSaveable(id) { mutableStateOf(snapshot.option("draft_file.$id")) }
    var draftFileContent by rememberSaveable(id) { mutableStateOf(snapshot.option("draft_file_content.$id")) }
    var draftFileBytes by rememberSaveable(id) { mutableStateOf(snapshot.option("draft_file_bytes.$id").toLongOrNull() ?: 0L) }
    // 正文可能较长，持久化到本机草稿而不是 Bundle，避免 saved-state 超过 Binder 预算。
    var draftAttachmentsJson by remember(id) { mutableStateOf(snapshot.option("draft_attachments.$id")) }
    val draftAttachments = remember(draftAttachmentsJson) { decodeDraftAttachments(draftAttachmentsJson) }
    val imageCountInDraft = remember(draftAttachments) { draftAttachments.count { it.kind == ChatAttachmentKind.IMAGE } }
    var uploadImageToRemote by remember(id, imageCountInDraft, activeModel?.id, activeModel?.historySource(), pinned?.id) {
        mutableStateOf(false)
    }

    var voiceInputMode by rememberSaveable(id) { mutableStateOf(false) }
    var voicePhase by remember(id) { mutableStateOf(VoicePhase.IDLE) }
    var voiceAmplitude by remember(id) { mutableFloatStateOf(0f) }
    var voiceHoldGesture by remember(id) { mutableStateOf(VoiceHoldGesture.SEND) }
    var pendingEnterVoiceMode by remember(id) { mutableStateOf(false) }
    var voiceDraftPrefix by remember(id) { mutableStateOf("") }
    var voiceModal by remember(id) { mutableStateOf<VoicePermissionModal?>(null) }
    var pendingVoiceMode by remember(id) { mutableStateOf(VoiceLaunchMode.SERVICE) }
    var speakingMessageId by remember(id) { mutableStateOf<String?>(null) }
    var editingMessageId by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var editingText by rememberSaveable(id) { mutableStateOf("") }
    var submittingEdit by remember(id) { mutableStateOf(false) }
    var viewingPhoto by remember { mutableStateOf<Entry?>(null) }
    var viewingArtifactId by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var savingJournal by remember(viewingArtifactId) { mutableStateOf(false) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isOnline by remember { mutableStateOf(isNetworkConnected(context)) }
    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                isOnline = isNetworkConnected(context)
            }
            override fun onLost(network: Network) {
                isOnline = isNetworkConnected(context)
            }
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                isOnline = isNetworkConnected(context)
            }
        }
        val registered = runCatching { cm?.registerDefaultNetworkCallback(callback) != null }.getOrDefault(false)
        onDispose {
            if (registered) runCatching { cm?.unregisterNetworkCallback(callback) }
        }
    }

    LaunchedEffect(voicePhase) {
        model.setVoiceOverlayActive(voicePhase != VoicePhase.IDLE)
    }
    DisposableEffect(model) {
        onDispose { model.setVoiceOverlayActive(false) }
    }

    val applyVoiceTranscript: (String, Boolean) -> Unit = { spoken, insertOnly ->
        val clean = sanitizeRecognizedSpeech(spoken)
        if (clean.isNotEmpty()) {
            val canDirectSend = voiceAutoSend && !insertOnly &&
                draft.isBlank() && draftFileContent.isEmpty() && draftAttachments.isEmpty() && !sending
            if (canDirectSend) {
                isOnline = isNetworkConnected(context)
                val willLocal = localReplyWithBrief(clean, snapshot, LocalDate.now(), pinned) != null
                if (activeModel != null && !willLocal && !isOnline) {
                    draft = clean.take(CHAT_TEXT_MAX_CHARS)
                    voiceInputMode = false
                    model.notify("当前设备离线，语音内容已保留在输入框中，可切回本机模式或联网后发送。")
                } else {
                    model.sendWithAttachments(
                        text = clean,
                        sessionId = id,
                        expectedModel = activeModel,
                        fromComposer = true,
                        onAccepted = {
                            if (draft == clean) draft = ""
                        },
                    )
                }
            } else {
                draft = mergeVoiceDraft(voiceDraftPrefix.ifEmpty { draft }, clean, CHAT_TEXT_MAX_CHARS)
                voiceInputMode = false
            }
        }
    }
    val latestApplyVoiceTranscript by rememberUpdatedState(applyVoiceTranscript)
    val latestApplyLiveDraft by rememberUpdatedState<(String) -> Unit> { spoken ->
        draft = mergeVoiceDraft(voiceDraftPrefix, spoken, CHAT_TEXT_MAX_CHARS)
    }

    val systemVoiceInput = remember(context, id) {
        NativeVoiceInput(
            context = context,
            onTranscript = { finalSpoken ->
                if (finalSpoken.isNotBlank()) latestApplyVoiceTranscript(finalSpoken, false)
            },
            onState = { next ->
                voicePhase = next.phase
                if (next.partialText.isNotEmpty()) latestApplyLiveDraft(next.partialText)
                if (next.permissionDenied) {
                    voiceModal = VoicePermissionModal.MIC_SETTINGS
                } else if (!next.notice.isNullOrBlank()) {
                    model.notify(next.notice)
                }
            },
        )
    }
    val startSystemVoiceFallback = {
        when {
            systemVoiceInput.isOnDeviceAvailable() -> systemVoiceInput.startListening(onDevice = true)
            systemVoiceInput.isServiceAvailable() -> {
                pendingVoiceMode = VoiceLaunchMode.SERVICE
                voiceModal = VoicePermissionModal.VOICE_SERVICE_CONSENT
            }
            systemVoiceInput.isIntentAvailable() -> {
                pendingVoiceMode = VoiceLaunchMode.INTENT
                voiceModal = VoicePermissionModal.VOICE_SERVICE_CONSENT
            }
            else -> model.notify("当前设备未能启动语音识别，请改用键盘输入。")
        }
    }
    val latestFallbackSystem by rememberUpdatedState(startSystemVoiceFallback)
    val latestVoiceFinished by rememberUpdatedState<(String, Boolean, String?, Boolean) -> Unit> { finalText, insertOnly, notice, permissionDenied ->
        if (finalText.isNotBlank()) {
            latestApplyVoiceTranscript(finalText, insertOnly)
        }
        if (permissionDenied) {
            voiceModal = VoicePermissionModal.MIC_SETTINGS
        } else if (!notice.isNullOrBlank() && finalText.isBlank()) {
            model.notify(notice)
        }
    }
    val holdVoice = remember(context, id) {
        HoldToTalkVoiceRecorder(
            context = context,
            onPhase = { next ->
                voicePhase = next
                if (next == VoicePhase.IDLE) {
                    voiceHoldGesture = VoiceHoldGesture.SEND
                    voiceAmplitude = 0f
                }
            },
            onAmplitude = { amp -> voiceAmplitude = amp },
            onFinished = { finalText, insertOnly, notice, permissionDenied ->
                latestVoiceFinished(finalText, insertOnly, notice, permissionDenied)
            },
            onFallbackSystem = { latestFallbackSystem() },
        )
    }
    LaunchedEffect(holdVoice, voiceLangMode) {
        if (!LocalSenseVoiceEngine.isLoadedFor(voiceLangMode) && holdVoice.isAvailable()) {
            delay(1200)
            holdVoice.preload(voiceLangMode)
        }
    }
    val speechReader = remember(context, id) {
        NativeSpeechReader(context) { activeId, error ->
            speakingMessageId = activeId
            if (!error.isNullOrBlank()) model.notify(error)
        }
    }
    val speechIntentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotEmpty()) latestApplyVoiceTranscript(spoken, false)
            else model.notify("未识别到有效语音文字，请重试或手动输入。")
        }
    }
    val hostLifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(holdVoice, systemVoiceInput, speechReader, hostLifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                voiceModal = null
                holdVoice.cancel()
                systemVoiceInput.cancel()
                speechReader.stop()
                model.setVoiceOverlayActive(false)
            }
        }
        hostLifecycle.addObserver(observer)
        onDispose {
            hostLifecycle.removeObserver(observer)
            holdVoice.release()
            systemVoiceInput.release()
            speechReader.release()
            model.setVoiceOverlayActive(false)
        }
    }
    val systemMicGranted = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val micLocallyDisabled = snapshot.isAppPermissionLocallyDisabled(PERM_KEY_MICROPHONE)
    val latestMicLocallyDisabled by rememberUpdatedState(micLocallyDisabled)
    val hasMicPermission = { systemMicGranted() && !latestMicLocallyDisabled }
    val requestOrEnableMic = {
        pendingEnterVoiceMode = true
        voiceModal = if (latestMicLocallyDisabled && systemMicGranted()) {
            VoicePermissionModal.MIC_APP_DISABLED
        } else {
            VoicePermissionModal.MIC_REQUEST
        }
    }
    val enterVoiceMode = {
        keyboard?.hide()
        focusManager.clearFocus()
        speechReader.stop()
        if (hasMicPermission()) {
            voiceInputMode = true
            if (holdVoice.isAvailable()) holdVoice.preload(voiceLangMode)
        } else {
            requestOrEnableMic()
        }
    }
    val exitVoiceMode = {
        voiceInputMode = false
        focusManager.clearFocus()
        keyboard?.hide()
        Unit
    }
    val startHoldVoice = {
        keyboard?.hide()
        focusManager.clearFocus()
        speechReader.stop()
        voiceDraftPrefix = draft
        voiceHoldGesture = VoiceHoldGesture.SEND
        if (holdVoice.isAvailable()) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            holdVoice.startRecording(voiceLangMode)
            true
        } else {
            startSystemVoiceFallback()
            false
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (latestMicLocallyDisabled) {
                model.setAppPermissionEnabled(PERM_KEY_MICROPHONE, true)
            }
            if (hostLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                if (pendingEnterVoiceMode || !voiceInputMode) {
                    voiceInputMode = true
                }
                pendingEnterVoiceMode = false
                if (holdVoice.isAvailable()) holdVoice.preload(voiceLangMode)
                model.notify("麦克风已就绪，按住下方按钮即可说话。")
            }
        } else {
            pendingEnterVoiceMode = false
            voicePhase = VoicePhase.IDLE
            voiceModal = VoicePermissionModal.MIC_SETTINGS
        }
    }

    LaunchedEffect(pendingVoiceChat, sending) {
        if (pendingVoiceChat && !sending) {
            model.consumeVoiceChat()
            enterVoiceMode()
        }
    }

    LaunchedEffect(pendingTextChat, sending) {
        if (pendingTextChat && !sending) {
            voiceInputMode = false
            withFrameNanos { }
            if (model.consumeTextChat()) {
                composerFocus.requestFocus()
                keyboard?.show()
            }
        }
    }

    LaunchedEffect(pendingPrefillPrompt) {
        if (!pendingPrefillPrompt.isNullOrBlank()) {
            val prefill = model.consumePrefillPrompt()
            if (!prefill.isNullOrBlank()) {
                voiceInputMode = false
                draft = prefill.take(CHAT_TEXT_MAX_CHARS)
            }
        }
    }

    val handlePickedUris: (List<Uri>, ChatAttachmentKind?) -> Unit = { uris, forcedKind ->
        if (uris.isNotEmpty()) scope.launch {
            val existingUris = draftAttachments.mapTo(hashSetOf()) { it.uri }
            val candidates = uris.filterNot { it.toString() in existingUris }
            val remainingSlots = CHAT_MAX_ATTACHMENTS_PER_MESSAGE - draftAttachments.size
            if (candidates.isEmpty() || remainingSlots <= 0) {
                model.notify(if (remainingSlots <= 0) "单条最多 $CHAT_MAX_ATTACHMENTS_PER_MESSAGE 个附件" else "所选附件已在草稿中")
                return@launch
            }
            val outcome = withContext(Dispatchers.IO) {
                importPickedUris(context, candidates, forcedKind, remainingSlots)
            }
            if (outcome.items.isNotEmpty()) {
                voiceInputMode = false
                val merged = appendDraftAttachments(draftAttachments, outcome.items)
                val retainedUris = merged.items.mapTo(hashSetOf()) { it.uri }
                outcome.items.filterNot { it.uri in retainedUris }.forEach { deleteDocumentPageAttachment(context, it.uri) }
                draftAttachmentsJson = encodeDraftAttachments(merged.items)
                if (outcome.items.any { it.kind == ChatAttachmentKind.IMAGE }) {
                    uploadImageToRemote = false
                }
                val notes = buildList {
                    if (merged.droppedOverflowCount > 0 || outcome.overflowSkipped > 0) add("单条最多 $CHAT_MAX_ATTACHMENTS_PER_MESSAGE 个附件，已忽略超出部分")
                    if (outcome.truncatedNames.isNotEmpty()) add("部分文本较长，发送时按上限合并")
                    if (outcome.errors.isNotEmpty()) add(outcome.errors.first())
                }
                if (notes.isNotEmpty()) model.notify(notes.joinToString("；"))
            } else if (outcome.errors.isNotEmpty()) {
                model.notify(outcome.errors.first())
            }
        }
    }

    val attachment = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        handlePickedUris(uris, null)
    }

    val photo = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        handlePickedUris(uris, ChatAttachmentKind.IMAGE)
    }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        handlePickedUris(uris, ChatAttachmentKind.VIDEO)
    }

    LaunchedEffect(id, draft, sending) {
        delay(250)
        if (!sending && draft != snapshot.option("draft.$id")) model.changeDraft(id, draft)
    }

    LaunchedEffect(id, draftAttachmentsJson, sending) {
        delay(250)
        if (!sending) model.changeDraftAttachments(id, draftAttachmentsJson)
    }

    val textAttachments = remember(draftAttachments) { draftAttachments.filter { it.isReadableTextFile } }
    val prepared = remember(draft, draftFile, draftFileContent, textAttachments) {
        prepareOutgoingText(draft, textAttachments, draftFile, draftFileContent)
    }
    val outgoingText = prepared.text
    val outgoingFile = prepared.fileNames
    val willUseLocalReply = remember(outgoingText, snapshot, pinned) {
        outgoingText.isNotEmpty() && localReplyWithBrief(outgoingText, snapshot, LocalDate.now(), pinned) != null
    }
    val scopeNotice = remember(outgoingText, outgoingFile, draftAttachments, uploadImageToRemote, pinned, activeModel, isOnline, willUseLocalReply) {
        val legacyTextCount = if (draftFileContent.isNotEmpty()) 1 else 0
        evaluateMultiAttachmentScope(
            draftText = outgoingText,
            textFileCount = textAttachments.size + legacyTextCount,
            imageCount = draftAttachments.count { it.kind == ChatAttachmentKind.IMAGE },
            videoCount = draftAttachments.count { it.kind == ChatAttachmentKind.VIDEO },
            binaryFileCount = draftAttachments.count { it.kind == ChatAttachmentKind.FILE && !it.isReadableTextFile },
            uploadImagesToRemote = uploadImageToRemote,
            pinnedBrief = pinned != null,
            activeModelName = activeModel?.name,
            isOnline = isOnline,
            willUseLocalReply = willUseLocalReply,
        )
    }

    val activeModelSummary = remember(snapshot.options, activeModel) {
        activeModel?.let { profile ->
            val modelLabel = snapshot.displayLabelForModel(profile.address, profile.model, profile.id)
            val effortText = reasoningBadgeText(profile.address, profile.model, profile.reasoningEffort)
            listOfNotNull(
                profile.name,
                modelLabel.takeIf { !it.equals(profile.name, ignoreCase = true) },
                effortText,
            ).joinToString(" · ")
        }
    }
    val status = when {
        sending -> "等待回复"
        pinned != null -> "简报追问 · 本机"
        activeModel != null && !isOnline -> "${activeModel.name} · 离线"
        activeModelSummary != null -> activeModelSummary
        else -> "本机助手 · 离线规则"
    }

    val colors = MaterialTheme.colorScheme
    val canSend = (outgoingText.isNotEmpty() || draftAttachments.isNotEmpty()) && !sending
    val sendPrepared = {
        if (canSend) {
            isOnline = isNetworkConnected(context)
            val typed = draft
            val attachedText = draftFileContent
            val attachmentsSnapshot = draftAttachments
            val attachmentsSnapshotJson = draftAttachmentsJson
            model.sendWithAttachments(
                text = outgoingText,
                sessionId = id,
                attachment = outgoingFile,
                draftAttachments = attachmentsSnapshot,
                uploadImageToRemote = uploadImageToRemote,
                expectedModel = activeModel,
                fromComposer = true,
                onAccepted = {
                    if (draft == typed) draft = ""
                    if (draftFileContent == attachedText) {
                        draftFile = ""
                        draftFileContent = ""
                        draftFileBytes = 0L
                    }
                    if (draftAttachmentsJson == attachmentsSnapshotJson) {
                        draftAttachmentsJson = ""
                        uploadImageToRemote = false
                    }
                    holdVoice.cancel()
                    systemVoiceInput.cancel()
                },
            )
        }
    }

    var confirmExcerpt by remember(id, prepared, draftAttachmentsJson, activeModel, uploadImageToRemote, pinned) {
        mutableStateOf(false)
    }
    val send: () -> Unit = {
        if (canSend && prepared.warning != null) {
            keyboard?.hide()
            confirmExcerpt = true
        } else sendPrepared()
    }
    if (confirmExcerpt) {
        ConfirmChatExcerpt(
            prepared = prepared,
            onDismiss = { confirmExcerpt = false },
            onConfirm = {
                confirmExcerpt = false
                sendPrepared()
            },
        )
    }

    val chatTopBgColor = colors.primaryContainer.copy(alpha = .65f).compositeOver(colors.background)
    val density = LocalDensity.current
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topHeaderHeight = statusTopDp + 64.dp
    val bottomDockSpace = FloatingNavSpace.current
    var showTools by remember { mutableStateOf(false) }
    var showTimestampBubble by remember { mutableStateOf(false) }
    val voiceActive = voicePhase != VoicePhase.IDLE
    var bottomOverlayHeightPx by remember { mutableIntStateOf(0) }
    // 等输入区量完再定位。占位行被回复替换时总行数可能不变，仍需把新确认卡滚入可见区域。
    val lastMessageId = messages.lastOrNull()?.id
    LaunchedEffect(id, totalChatRows, lastMessageId, target, bottomOverlayHeightPx > 0) {
        if (totalChatRows == 0 || bottomOverlayHeightPx == 0) return@LaunchedEffect
        val found = target?.let { t -> messages.indexOfFirst { it.id == t } } ?: -1
        withFrameNanos { }
        list.scrollToItem(if (found >= 0) found + headerOffset else totalChatRows - 1)
    }
    val bottomContentInset = if (bottomOverlayHeightPx > 0) {
        with(density) { bottomOverlayHeightPx.toDp() }
    } else {
        bottomDockSpace + 72.dp
    }

    Box(Modifier.fillMaxSize()) {
        // 1) 全屏通透内容滚动层：顶部穿过顶栏在状态栏/顶栏背后渐隐，底部延展至悬浮导航栏以下（输入框上方零白雾）
        if (messages.isEmpty() && !sending) {
            val emptyScroll = rememberScrollState()
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(emptyScroll)
                    .padding(
                        start = PageGutter,
                        end = PageGutter,
                        top = topHeaderHeight + 16.dp,
                        bottom = bottomContentInset + 16.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AssistantWhaleStage(
                    motion = motion,
                    model = model,
                    onEatRice = { model.send("吃白饭", id) },
                    onOpenProfile = { nav.navigate("whale") },
                )
                Text("今天想一起做什么？", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Muted("支持语音转写、多图片/视频/文件附件，助手结果可预览和导出。")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (pinned == null) {
                        PromptChip(onClick = { model.send("今日简报", id) }, label = { Text("今日简报") })
                        PromptChip(onClick = { draft = "记住：" }, label = { Text("记住一件事") })
                    } else PromptChip(onClick = { model.send("这份简报有哪些日程？", id) }, label = { Text("查这份简报的日程") })
                }
            }
        } else {
            val viewportHeightState = remember(id) { mutableIntStateOf(0) }
            LaunchedEffect(id) {
                var prevHeight = 0
                snapshotFlow { viewportHeightState.intValue }.collect { nextHeight ->
                    if (prevHeight > 0 && nextHeight > 0 && nextHeight < prevHeight) {
                        val delta = prevHeight - nextHeight
                        val layout = list.layoutInfo
                        val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                        val nearBottom = !list.canScrollForward ||
                            (layout.totalItemsCount > 0 && lastVisible >= layout.totalItemsCount - 2)
                        if (nearBottom) {
                            // 键盘逐帧升起（视口变矮）时，以 1:1 像素紧贴输入条上推最新消息；
                            // 键盘收回（视口变高）时由 LazyColumn 自然回展，防止最新消息被过度拉回底部遮挡。
                            list.scrollBy(delta.toFloat())
                        }
                    }
                    if (nextHeight > 0) prevHeight = nextHeight
                }
            }
            LazyColumn(
                Modifier
                    .fillMaxSize()
                    .onSizeChanged { size ->
                        if (size.height > 0 && viewportHeightState.intValue != size.height) {
                            viewportHeightState.intValue = size.height
                        }
                    },
                list,
                contentPadding = PaddingValues(
                    start = PageGutter,
                    end = PageGutter,
                    top = topHeaderHeight + 10.dp,
                    bottom = bottomContentInset + 10.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(PageSpacing),
            ) {
                if (replacedTurns.isNotEmpty()) {
                    item(key = "replaced-turns") {
                        ReplacedTurnsPanel(turns = replacedTurns)
                    }
                }
                itemsIndexed(messages, key = { _, it -> it.id }) { idx, message ->
                    val isLastUserSending = sending && messages.lastOrNull()?.id == message.id && message.tag in setOf("user", "user_remote")
                    val isEditing = editingMessageId == message.id && message.tag in setOf("user", "user_remote")
                    val showTurnTime = shouldShowTurnTimestamp(messages, idx, mode = timestampMode)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (showTurnTime) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = if (idx == 0) 0.dp else 4.dp, bottom = 2.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = formatChatTurnTime(message.updatedAt.takeIf { it > 0L } ?: message.createdAt, nowMillis),
                                    fontSize = 12.sp,
                                    color = colors.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        val bubble = if (message.tag == NOTIFICATION_PREVIEW_TAG) {
                            val previews by NotificationStore.previews.collectAsStateWithLifecycle()
                            previews[message.id]?.let { message.copy(body = it) } ?: message
                        } else message
                        ChatBubble(
                            item = bubble,
                            isEditing = isEditing,
                            editingText = if (isEditing) editingText else "",
                            submittingEdit = submittingEdit,
                            canEdit = (!sending || isLastUserSending) && !submittingEdit,
                            retractMode = isLastUserSending,
                            isSpeaking = speakingMessageId == message.id,
                            onEditingTextChange = { editingText = it.chatPrefix(CHAT_MULTI_TEXT_MAX_CHARS) },
                            onStartEdit = {
                                speechReader.stop()
                                if (isLastUserSending) model.cancelActiveSend()
                                editingMessageId = message.id
                                editingText = message.body
                            },
                            onCancelEdit = {
                                if (!submittingEdit) {
                                    editingMessageId = null
                                    editingText = ""
                                }
                            },
                            onSubmitEdit = {
                                val trimmed = editingText.trim()
                                if (trimmed.isNotEmpty() && !submittingEdit && !sending) {
                                    submittingEdit = true
                                    model.editAndRerunMessage(id, message.id, trimmed) { ok ->
                                        submittingEdit = false
                                        if (ok) {
                                            editingMessageId = null
                                            editingText = ""
                                        }
                                    }
                                }
                            },
                            onCopy = {
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                cm?.setPrimaryClip(ClipData.newPlainText("会话消息", message.body))
                                model.notify("已复制到剪贴板")
                            },
                            onToggleSpeak = { speechReader.toggle(message.id, message.body) },
                            onOpenPhoto = { viewingPhoto = message },
                            onOpenVideo = { openMediaEntryWithSystem(context, message, "video/*", model) },
                            onOpenFile = { openMediaEntryWithSystem(context, message, "*/*", model) },
                            onOpenArtifact = { viewingArtifactId = message.id },
                        )
                        val msgProposals = proposals[message.id].orEmpty()
                        if (msgProposals.isNotEmpty()) {
                            val pendingIds = msgProposals.filter { it.tag == "pending" }.map { it.id }
                            Column(
                                modifier = Modifier.padding(start = 42.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (pendingIds.size >= 2) {
                                    Panel {
                                        Column(
                                            Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text("共 ${pendingIds.size} 项待确认", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                val irreversible = msgProposals.count { item ->
                                    item.tag == "pending" && (item.day == DEVICE_PROPOSAL_DAY ||
                                        item.readAgentProposal()?.let { it.kind == Kind.MEMORY && it.delete } == true)
                                }
                                if (irreversible > 0) Muted("其中 $irreversible 项涉及删除私人记忆或设备操作，确认后不可撤销。", small = true)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                PrimaryButton(onClick = { model.resolveProposalsBatch(pendingIds, true) }) {
                                                    Text("全部确认（${pendingIds.size}）")
                                                }
                                                LinkButton(onClick = { model.resolveProposalsBatch(pendingIds, false) }) {
                                                    Text("全部拒绝")
                                                }
                                            }
                                        }
                                    }
                                }
                                msgProposals.forEach { item ->
                                    ProposalCard(item, model)
                                }
                            }
                        }
                    }
                }
                if (sending) item { Muted(if (motion == WhaleMotion.THINK) "鲸鱼娘正在思考…" else "正在处理…") }
            }
        }

        // 2) 顶部渐进渐出柔和遮罩 + 无硬分割线悬浮顶栏（适配全局顶部渐隐收敛）
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(topHeaderHeight + 24.dp)
                    .background(
                        Brush.verticalGradient(
                            0.0f to chatTopBgColor,
                            0.50f to chatTopBgColor.copy(alpha = 0.96f),
                            0.74f to chatTopBgColor.copy(alpha = 0.78f),
                            0.90f to chatTopBgColor.copy(alpha = 0.30f),
                            1.0f to Color.Transparent,
                        ),
                    ),
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = PageGutter, end = 12.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Avatar(true, 43, { nav.navigate("whale") }, "鲸鱼娘角色主页")
                Column(Modifier.weight(1f).clip(MaterialTheme.shapes.small).actionFeedback(label = "选择对话模型") { choosingModel = true }
                    .heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
                    Text("鲸鱼娘", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(status, color = if (activeModel != null && !isOnline && pinned == null) colors.error else colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, modifier = Modifier.weight(1f, fill = false))
                        Icon(AppIcons.ArrowDropDown, null, Modifier.size(16.dp), colors.onSurfaceVariant)
                    }
                }
                ActionIcon(onClick = { nav.navigate("chat-search") }) { Icon(AppIcons.Search, "搜索会话") }
                var options by remember { mutableStateOf(false) }
                val everyTurnTime = timestampMode == ChatTimestampMode.EVERY_TURN
                Box {
                    ActionIcon(onClick = { options = true }) { Icon(AppIcons.MoreHoriz, "会话选项") }
                    DropdownMenu(options, { options = false }) {
                        DropdownMenuItem(text = { Text("助手能力") }, onClick = { options = false; nav.navigate(AGENT_CAPABILITIES_ROUTE) })
                        DropdownMenuItem(text = { Text("助手权限") }, onClick = { options = false; nav.navigate(AGENT_PERMISSIONS_ROUTE) })
                        DropdownMenuItem(text = { Text("会话历史") }, onClick = { options = false; nav.navigate("sessions") })
                        DropdownMenuItem(text = { Text("新建会话") }, enabled = !sending, onClick = { options = false; model.newSession() })
                        DropdownMenuItem(
                            text = { Text(if (everyTurnTime) "时间显示：每轮都显示" else "时间显示：5 分钟聚合") },
                            onClick = {
                                options = false
                                showTimestampBubble = true
                            },
                        )
                        DropdownMenuItem(text = { Text("鲸鱼娘动作") }, onClick = { options = false; nav.navigate("whale") })
                    }
                    AnchorBubbleTooltip(
                        expanded = showTimestampBubble,
                        title = if (everyTurnTime) "恢复 5 分钟聚合显示时间？" else "改为每轮对话都显示时间？",
                        message = if (everyTurnTime) {
                            "当前每轮消息上方都会显示时间。切回默认模式后，仅在间隔 5 分钟或跨自然日时显示一次，连续对话更紧凑。"
                        } else {
                            "默认每间隔 5 分钟或跨自然日显示一次（支持今天、昨天与星期格式）。开启后每发出一轮消息都会居中显示时间。"
                        },
                        onDismiss = { showTimestampBubble = false },
                        actionLabel = if (everyTurnTime) "恢复 5 分钟聚合" else "开启每轮显示",
                        onAction = {
                            val next = if (everyTurnTime) ChatTimestampMode.SMART else ChatTimestampMode.EVERY_TURN
                            model.setting(CHAT_TIMESTAMP_MODE_OPTION, next.optionValue)
                            showTimestampBubble = false
                            model.notify(if (next == ChatTimestampMode.EVERY_TURN) "已开启每轮对话都显示时间" else "已恢复默认 5 分钟聚合显示")
                        },
                    )
                }
            }
        }

        if (choosingModel) {
            ChatModelPicker(
                snapshot = snapshot,
                profiles = remember(snapshot.options) { snapshot.modelProfiles() },
                selectedId = activeModel?.id,
                sending = sending,
                onDismiss = { choosingModel = false },
                onPick = {
                    choosingModel = false
                    model.selectModel(it)
                },
                onManage = {
                    choosingModel = false
                    nav.navigate("model")
                },
            )
        }

        // 3) 底部悬浮输入区与多层弥散光效（常态上方零白雾，导航栏以下渐隐由宿主层统一收敛）
        val latestSending by rememberUpdatedState(sending)
        val latestVoicePhase by rememberUpdatedState(voicePhase)
        val latestVoiceAutoSend by rememberUpdatedState(voiceAutoSend)
        val latestVoiceInputMode by rememberUpdatedState(voiceInputMode)
        val latestHasMicPermission by rememberUpdatedState(hasMicPermission)
        val latestStartHoldVoice by rememberUpdatedState(startHoldVoice)
        val latestEnterVoiceMode by rememberUpdatedState(enterVoiceMode)
        val latestExitVoiceMode by rememberUpdatedState(exitVoiceMode)
        val onRequestMicPermission: () -> Unit = { requestOrEnableMic() }
        val latestRequestMic by rememberUpdatedState(onRequestMicPermission)
        val onFinishHoldVoice: () -> Unit = {
            if (holdVoice.isActive()) {
                holdVoice.finishRecording(insertOnly = !latestVoiceAutoSend)
            } else {
                systemVoiceInput.stopListening()
            }
        }
        val latestFinishHoldVoice by rememberUpdatedState(onFinishHoldVoice)
        val onCancelHoldVoice: () -> Unit = {
            holdVoice.cancel()
            systemVoiceInput.cancel()
            voiceHoldGesture = VoiceHoldGesture.SEND
        }
        val latestCancelHoldVoice by rememberUpdatedState(onCancelHoldVoice)
        val onVoiceGestureChanged: (VoiceHoldGesture) -> Unit = { next ->
            if (voiceHoldGesture != next) {
                voiceHoldGesture = next
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
        val latestVoiceGestureChanged by rememberUpdatedState(onVoiceGestureChanged)

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    if (!voiceActive && coords.size.height > 0) {
                        bottomOverlayHeightPx = coords.size.height
                    }
                },
        ) {
            if (pinned != null) Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                shape = RoundedCornerShape(16.dp),
                color = colors.surface.copy(alpha = 0.94f),
                shadowElevation = 2.dp,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LinkButton(onClick = { nav.openBriefReport(pinned.id) }, modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(end = 6.dp)) {
                        Text(pinned.briefLabel(), Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ActionIcon(onClick = { model.clearPinnedBrief(id) }, enabled = !sending) { Icon(AppIcons.Close, "移除简报引用") }
                }
            }
            DraftAttachmentPanel(
                draftAttachments = draftAttachments,
                legacyDraftFile = draftFile,
                legacyDraftFileBytes = draftFileBytes,
                legacyDraftFileContent = draftFileContent,
                excerptWarning = prepared.warning,
                uploadImageToRemote = uploadImageToRemote,
                activeModelName = activeModel?.name,
                pinnedBrief = pinned != null,
                scopeNotice = scopeNotice,
                onRemoveAttachment = { uri ->
                    if (!sending) {
                        draftAttachmentsJson = encodeDraftAttachments(draftAttachments.filterNot { it.uri == uri })
                        deleteDocumentPageAttachment(context, uri)
                        if (draftAttachments.none { it.uri != uri && it.kind == ChatAttachmentKind.IMAGE }) {
                            uploadImageToRemote = false
                        }
                    }
                },
                onClearAllAttachments = {
                    if (!sending) {
                        draftAttachments.forEach { deleteDocumentPageAttachment(context, it.uri) }
                        draftAttachmentsJson = ""
                        uploadImageToRemote = false
                    }
                },
                onClearLegacyFile = {
                    if (draftFileContent.isEmpty()) model.notify("已移除旧附件标记，之前导入的文字仍在输入框中。")
                    draftFile = ""
                    draftFileContent = ""
                    draftFileBytes = 0L
                    model.changeDraftFile(id, "", "", 0L)
                },
                onToggleUploadImage = { uploadImageToRemote = it },
                onSwitchLocalMode = {
                    model.selectModel(null)
                },
            )
            Box(modifier = Modifier.fillMaxWidth()) {
                VoiceAmbientGlowBackdrop(
                    visible = voiceActive,
                    isCancel = voicePhase == VoicePhase.LISTENING && voiceHoldGesture == VoiceHoldGesture.CANCEL,
                    amplitude = voiceAmplitude,
                    bottomSpace = bottomDockSpace,
                    modifier = Modifier.matchParentSize(),
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AnimatedVisibility(
                        visible = voiceActive,
                        enter = fadeIn(tween(100)),
                        exit = fadeOut(tween(110)),
                    ) {
                        val hintText = when {
                            voicePhase == VoicePhase.PROCESSING -> "正在识别语音…"
                            voiceHoldGesture == VoiceHoldGesture.CANCEL -> "松手取消"
                            voiceAutoSend -> "松手发送，上滑取消"
                            else -> "松手转文字，上滑取消"
                        }
                        val hintColor = if (voicePhase == VoicePhase.LISTENING && voiceHoldGesture == VoiceHoldGesture.CANCEL) {
                            colors.error
                        } else {
                            colors.onSurfaceVariant
                        }
                        Text(
                            text = hintText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = hintColor,
                            modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        // 常规双形态输入条始终留在组合树中，录音期间仅视觉隐退，避免 pointerInput 节点销毁中断手势流
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .alpha(if (voiceActive) 0f else 1f),
                            shape = RoundedCornerShape(28.dp),
                            color = colors.surface,
                            shadowElevation = if (voiceActive) 0.dp else 4.dp,
                            border = BorderStroke(
                                1.dp,
                                if (composerFocused && !voiceInputMode) colors.primary else colors.outlineVariant,
                            ),
                        ) {
                            // 双层输入卡（参考豆包）：上层全宽输入/按住说话，下层功能键，
                            // 输入不再被功能键挤到一侧；「智能搜索」小胶囊蓝色靠左、与附件键保持 8dp 安全距离。
                            Column(Modifier.padding(horizontal = 6.dp, vertical = 6.dp)) {
                                if (voiceInputMode) {
                                    var holdAreaWindowTop by remember(id) { mutableFloatStateOf(0f) }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 44.dp)
                                            .clip(RoundedCornerShape(22.dp))
                                            .onGloballyPositioned { holdAreaWindowTop = it.positionInWindow().y }
                                            .semantics {
                                                role = Role.Button
                                                contentDescription = "按住说话"
                                            }
                                            .pointerInput(id) {
                                                val cancelThresholdPx = 64.dp.toPx()
                                                awaitEachGesture {
                                                    val down = awaitFirstDown(requireUnconsumed = false)
                                                    if (latestSending || latestVoicePhase != VoicePhase.IDLE) return@awaitEachGesture
                                                    down.consume()
                                                    if (!latestHasMicPermission()) {
                                                        latestRequestMic()
                                                        return@awaitEachGesture
                                                    }
                                                    val started = latestStartHoldVoice()
                                                    if (!started) return@awaitEachGesture

                                                    val startWindowY = holdAreaWindowTop + down.position.y
                                                    var gesture = VoiceHoldGesture.SEND
                                                    var finishedNormally = false
                                                    try {
                                                        while (true) {
                                                            val event = awaitPointerEvent()
                                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                            val dragY = (holdAreaWindowTop + change.position.y) - startWindowY
                                                            val nextGesture = resolveVoiceHoldGesture(dragY, cancelThresholdPx)
                                                            if (nextGesture != gesture) {
                                                                gesture = nextGesture
                                                                latestVoiceGestureChanged(gesture)
                                                            }
                                                            change.consume()
                                                            if (!change.pressed) {
                                                                finishedNormally = true
                                                                break
                                                            }
                                                        }
                                                    } catch (e: CancellationException) {
                                                        latestCancelHoldVoice()
                                                        throw e
                                                    }
                                                    if (!finishedNormally || gesture == VoiceHoldGesture.CANCEL) {
                                                        latestCancelHoldVoice()
                                                    } else {
                                                        latestFinishHoldVoice()
                                                    }
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = if (sending) "正在等待回复…" else "按住说话",
                                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (sending) colors.onSurfaceVariant else colors.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                } else {
                                    BasicTextField(
                                        value = draft,
                                        onValueChange = { draft = it.chatPrefix(CHAT_TEXT_MAX_CHARS) },
                                        modifier = Modifier.fillMaxWidth().focusRequester(composerFocus)
                                            .onFocusChanged { composerFocused = it.isFocused },
                                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                                        cursorBrush = SolidColor(colors.primary),
                                        maxLines = 4,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                        keyboardActions = KeyboardActions(onSend = { send() }),
                                        decorationBox = { input ->
                                            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 10.dp),
                                                contentAlignment = Alignment.CenterStart) {
                                                if (draft.isEmpty()) Text(
                                                    if (draftAttachments.isNotEmpty()) "补充说明" else "点击输入或按住说话...",
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = colors.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                input()
                                            }
                                        },
                                    )
                                }

                                Row(
                                    Modifier.fillMaxWidth().padding(top = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ActionIcon(
                                        onClick = {
                                            keyboard?.hide()
                                            focusManager.clearFocus()
                                            showTools = true
                                        },
                                        enabled = !sending && !voiceActive,
                                    ) { AnimatedAppIcon(AppIconMotion.Attachments, showTools, if (showTools) "关闭附件面板" else "添加到对话") }

                                    // 统一每会话联网开关：单个「智能搜索」小胶囊键（蓝色、靠左，与附件键 8dp 间距）。
                                    // 关闭=公共（系统默认），开启=供应商服务端；所有供应商可见（WEB_SEARCH 开启时），不支持如实回退。
                                    if (snapshot.allowsAgent(AgentScope.WEB_SEARCH)) {
                                        val hostedOn = sessionWebMode(snapshot, id) == "hosted"
                                        val webKind = hostedKind(activeModel)
                                        val webSupported = hostedSupported(webKind, activeModel)
                                        SmartSearchCapsule(
                                            hostedOn = hostedOn,
                                            supported = webSupported,
                                            onToggle = {
                                                model.setting(CHAT_WEBMODE_OPTION_PREFIX + id, if (hostedOn) "public" else "hosted")
                                                if (!hostedOn && !webSupported) {
                                                    model.notify(hostedUnsupportedHint(webKind, activeModel))
                                                }
                                            },
                                        )
                                    }
                                    Spacer(Modifier.weight(1f))
                                    if (!voiceInputMode && (canSend || sending)) {
                                        PrimaryIcon(onClick = send, enabled = canSend && !voiceActive) {
                                            Icon(AppIcons.Send, "发送")
                                        }
                                    } else {
                                        VoiceModeToggleButton(
                                            sessionKey = id,
                                            voiceInputMode = voiceInputMode,
                                            enabled = (!sending || voiceInputMode) && !voiceActive,
                                            latestVoiceInputMode = { latestVoiceInputMode },
                                            latestSending = { latestSending },
                                            latestVoicePhase = { latestVoicePhase },
                                            hasMicPermission = { latestHasMicPermission() },
                                            onTapEnterVoiceMode = { latestEnterVoiceMode() },
                                            onTapExitVoiceMode = { latestExitVoiceMode() },
                                            onRequestMicPermission = { latestRequestMic() },
                                            onStartHoldVoice = { latestStartHoldVoice() },
                                            onGestureChange = { latestVoiceGestureChanged(it) },
                                            onFinishHoldVoice = { latestFinishHoldVoice() },
                                            onCancelHoldVoice = { latestCancelHoldVoice() },
                                        )
                                    }
                                }
                            }
                        }

                        if (voiceActive) {
                            VoiceWaveformCapsule(
                                phase = voicePhase,
                                gesture = voiceHoldGesture,
                                amplitude = voiceAmplitude,
                                modifier = Modifier.matchParentSize(),
                            )
                        }
                    }
                    // 保持与悬浮导航栏等高的底部光效呼吸区，使声波胶囊原地亮起绝不下坠
                    Spacer(Modifier.height(bottomDockSpace))
                }
            }
        }
        if (showTools) {
            ModalBottomSheet(onDismissRequest = { showTools = false }) {
                Column(
                    Modifier.fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                ) {
                    SectionTitle("添加到对话")
                    MenuRow(AppIcons.Image, "添加图片", "可多选，单张 ≤ 8 MB") {
                        showTools = false
                        photo.launch(arrayOf("image/*"))
                    }
                    MenuRow(AppIcons.PlayArrow, "添加视频", "可多选，单个 ≤ 50 MB · 仅本机") {
                        showTools = false
                        videoPicker.launch(arrayOf("video/*"))
                    }
                    MenuRow(AppIcons.AttachFile, "添加文件", "可多选，文本自动读取，其余 ≤ 10 MB") {
                        showTools = false
                        attachment.launch(arrayOf("*/*"))
                    }
                    MenuRow(AppIcons.AudioLines, "按住说话", "切换至离线语音模式") {
                        showTools = false
                        enterVoiceMode()
                    }
                    HcInsetDivider(Modifier.padding(vertical = 3.dp))
                    MenuRow(AppIcons.EmojiEmotions, "发送吃白饭贴图") { showTools = false; model.send("吃白饭", id) }
                    MenuRow(AppIcons.WbSunny, "查看今日简报") { showTools = false; model.send("今日简报", id) }
                    MenuRow(AppIcons.DarkMode, "查看晚间简报") { showTools = false; model.send("晚间简报", id) }
                }
            }
        }
    }

    viewingPhoto?.let { photoEntry ->
        ChatPhotoViewerDialog(photoEntry) { viewingPhoto = null }
    }
    when (voiceModal) {
        VoicePermissionModal.MIC_REQUEST -> PermissionModalDialog(
            spec = AppPermissionModals.microphone(forSettings = false),
            onConfirm = {
                voiceModal = null
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            },
            onDismiss = {
                pendingEnterVoiceMode = false
                voiceModal = null
            },
        )
        VoicePermissionModal.MIC_APP_DISABLED -> PermissionModalDialog(
            spec = AppPermissionModals.appPermissionLocallyDisabled(
                permissionTitle = "麦克风录音",
                usageScene = "用于助手按住说话离线语音转文字（内置 SenseVoice 模型）。",
            ),
            onConfirm = {
                voiceModal = null
                model.setAppPermissionEnabled(PERM_KEY_MICROPHONE, true)
                if (systemMicGranted()) {
                    if (pendingEnterVoiceMode || !voiceInputMode) voiceInputMode = true
                    pendingEnterVoiceMode = false
                    if (holdVoice.isAvailable()) holdVoice.preload(voiceLangMode)
                    model.notify("已重新开启麦克风录音。")
                } else {
                    micPermission.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            onDismiss = {
                pendingEnterVoiceMode = false
                voiceModal = null
            },
        )
        VoicePermissionModal.MIC_SETTINGS -> PermissionModalDialog(
            spec = AppPermissionModals.microphone(forSettings = true),
            onConfirm = {
                voiceModal = null
                if (!openAppPermissionSettings(context)) model.notify("未能打开应用权限设置页")
            },
            onDismiss = { voiceModal = null },
        )
        VoicePermissionModal.VOICE_SERVICE_CONSENT -> PermissionModalDialog(
            spec = AppPermissionModals.voiceServiceConsent(),
            onConfirm = {
                voiceModal = null
                if (pendingVoiceMode == VoiceLaunchMode.SERVICE) {
                    systemVoiceInput.startListening(onDevice = false)
                } else {
                    runCatching { speechIntentLauncher.launch(buildSystemSpeechIntent()) }
                        .onFailure { model.notify("当前设备未能启动系统语音输入面板，请改用键盘输入。") }
                }
            },
            onDismiss = { voiceModal = null },
        )
        null -> Unit
    }

    val artifactId = viewingArtifactId
    val artifact = remember(snapshot, artifactId) { artifactId?.let(snapshot::chatArtifact) }
    if (artifactId != null && artifact != null) {
        ChatArtifactDialog(
            artifact = artifact,
            savingJournal = savingJournal,
            onCopy = {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText(artifact.title, artifact.body))
                model.notify("已复制全文到剪贴板")
            },
            onExportMarkdown = { exportArtifact(artifactId, ArtifactExportFormat.MARKDOWN) },
            onExportText = { exportArtifact(artifactId, ArtifactExportFormat.TEXT) },
            onSaveJournal = {
                savingJournal = true
                model.saveArtifactToJournal(artifact) { saved ->
                    savingJournal = false
                    if (saved && viewingArtifactId == artifactId) viewingArtifactId = null
                }
            },
            onDismiss = { viewingArtifactId = null },
        )
    }
}

@Composable
private fun ChatBubble(
    item: Entry,
    isEditing: Boolean,
    editingText: String,
    submittingEdit: Boolean,
    canEdit: Boolean,
    retractMode: Boolean,
    isSpeaking: Boolean,
    onEditingTextChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onSubmitEdit: () -> Unit,
    onCopy: () -> Unit,
    onToggleSpeak: () -> Unit,
    onOpenPhoto: () -> Unit,
    onOpenVideo: () -> Unit,
    onOpenFile: () -> Unit,
    onOpenArtifact: () -> Unit,
) {
    val user = item.tag in setOf("user", "user_remote") || item.tag in CHAT_MEDIA_MESSAGE_TAGS
    val isEditableUserText = item.tag in setOf("user", "user_remote") && item.body.isNotBlank()
    val isAssistantReply = item.tag in setOf("agent", "remote") && item.body.isNotBlank()
    val colors = MaterialTheme.colorScheme
    val hc = hcColors
    val dark = LocalDark.current
    val bubbleShape = ContinuousRoundedShape(18.dp)
    val canPreviewArtifact = item.canPreviewChatArtifact()
    val showExcerpt = canPreviewArtifact && item.body.length > CHAT_TEXT_MAX_CHARS
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (user) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = if (user) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Top,
        ) {
            if (!user) { Avatar(true, 34); Spacer(Modifier.width(8.dp)) }
            val baseBubble = Modifier
                .widthIn(max = 480.dp)
                .weight(1f, fill = isEditing)
                .clip(bubbleShape)
            val themedBubble = if (user) {
                baseBubble.background(hc.accentSoft)
            } else {
                baseBubble.systemMaterial(hc.surface, if (dark) 0.80f else 0.88f, 18.dp)
            }
            Column(
                themedBubble.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (item.flag && item.tag in setOf("user", "user_remote")) {
                    Artwork(R.drawable.rice_sticker, "吃白饭贴图", Modifier.size(112.dp).clip(MaterialTheme.shapes.small), 112.dp, ContentScale.Crop)
                }
                when {
                    item.tag == "image" -> ChatPhoto(item, onOpenPhoto)
                    item.tag == "video" -> ChatVideoCard(item, onOpenVideo)
                    item.tag == "file" -> ChatFileCard(item, onOpenFile)
                    isEditing -> {
                        OutlinedTextField(
                            value = editingText,
                            onValueChange = onEditingTextChange,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !submittingEdit,
                            label = { Text("修改消息内容") },
                            minLines = 2,
                            maxLines = 6,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LinkButton(onClick = onCancelEdit, enabled = !submittingEdit) { Text("取消") }
                            PrimaryButton(
                                onClick = onSubmitEdit,
                                enabled = !submittingEdit && editingText.trim().isNotEmpty(),
                            ) {
                                Text(if (submittingEdit) "保存中…" else "保存并重跑")
                            }
                        }
                    }
                    else -> {
                        if (item.day.isNotEmpty()) Muted(item.day, small = true)
                        if (isAssistantReply) {
                            val formattedReply = remember(item.body, colors, hc.brand) {
                                buildAssistantReplyAnnotatedString(item.body, colors, hc.brand)
                            }
                            Text(
                                text = formattedReply,
                                fontSize = 15.sp,
                                lineHeight = 23.sp,
                                maxLines = if (showExcerpt) 8 else Int.MAX_VALUE,
                                overflow = TextOverflow.Ellipsis,
                                color = colors.onSurface,
                            )
                            if (item.reminder.startsWith(WEB_META_PREFIX)) {
                                val webMeta = remember(item.reminder) { readHostedWebMeta(item.reminder) }
                                val webReferences = remember(item.reminder) {
                                    webMeta?.let { hostedReferences(it) }.orEmpty()
                                }
                                if (webReferences.isNotEmpty()) {
                                    Muted("本轮由 ${webMeta?.kind?.label ?: "DeepSeek"} 服务端联网检索，引用来源：")
                                    webReferences.forEachIndexed { index, reference ->
                                        Text(
                                            text = buildAnnotatedString {
                                                appendReplyTextWithLinks("${index + 1}. ${reference.title} ${reference.url}", hc.brand)
                                            },
                                            fontSize = 12.sp,
                                            lineHeight = 18.sp,
                                            color = hc.secondaryLabel,
                                        )
                                    }
                                }
                            }
                        } else {
                            Text(
                                item.body,
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                maxLines = if (showExcerpt) 8 else Int.MAX_VALUE,
                                overflow = TextOverflow.Ellipsis,
                                color = when {
                                    item.tag == "error" -> colors.error
                                    user -> colors.onPrimaryContainer
                                    else -> colors.onSurface
                                },
                            )
                        }
                        if (isAssistantReply || canPreviewArtifact) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (isAssistantReply) {
                                    LinkButton(
                                        onClick = onToggleSpeak,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (isSpeaking) AppIcons.StopCircle else AppIcons.PlayArrow,
                                            contentDescription = if (isSpeaking) "停止朗读" else "系统语音朗读",
                                            modifier = Modifier.size(15.dp),
                                            tint = if (isSpeaking) colors.error else colors.primary,
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            if (isSpeaking) "停止朗读" else "朗读",
                                            fontSize = 12.sp,
                                            color = if (isSpeaking) colors.error else colors.primary,
                                        )
                                    }
                                } else Spacer(Modifier.width(1.dp))
                                if (canPreviewArtifact) {
                                    LinkButton(
                                        onClick = onOpenArtifact,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) { Text(if (showExcerpt) "查看全文 · 导出" else "查看产物 · 导出", fontSize = 12.sp) }
                                }
                            }
                        }
                    }
                }
            }
            if (user) { Spacer(Modifier.width(8.dp)); Avatar(false, 34) }
        }
        if (isEditableUserText && !isEditing) {
            Row(
                modifier = Modifier.padding(end = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                LinkButton(
                    onClick = onCopy,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) { Text("复制", fontSize = 12.sp) }
                LinkButton(
                    onClick = onStartEdit,
                    enabled = canEdit,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Icon(AppIcons.Edit, null, Modifier.size(13.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(if (retractMode) "撤回并修改" else "编辑", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun ReplacedTurnsPanel(turns: List<ReplacedChatTurn>) {
    var expanded by rememberSaveable(turns.size) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Panel {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .actionFeedback(label = "切换编辑前记录") { expanded = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(AppIcons.History, null, Modifier.size(18.dp), colors.primary)
            Text(
                text = "查看编辑前的记录（${turns.size} 次）",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) AppIcons.ArrowUpward else AppIcons.ArrowDropDown,
                contentDescription = if (expanded) "收起" else "展开",
                modifier = Modifier.size(16.dp),
                tint = colors.onSurfaceVariant,
            )
        }
        if (expanded) {
            turns.asReversed().forEachIndexed { idx, turn ->
                if (idx > 0) HcInsetDivider()
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Muted("修改于 ${formatTime(turn.at)}", small = true)
                    turn.messages.forEach { msg ->
                        val speaker = when (msg.role) {
                            "user", "image", "video", "file" -> "你"
                            "error" -> "提示"
                            else -> "鲸鱼娘"
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(colors.surfaceVariant.copy(alpha = 0.45f))
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(speaker, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
                            if (msg.attachment.isNotEmpty()) Muted("附件：${msg.attachment}", small = true)
                            Text(msg.body, fontSize = 13.sp, lineHeight = 19.sp, color = colors.onSurface)
                        }
                    }
                }
            }
        }
    }
}

private data class ImportedTextFile(
    val name: String,
    val content: String,
    val sizeBytes: Long,
    val truncated: Boolean,
)

private data class PickedImportOutcome(
    val items: List<DraftAttachment>,
    val truncatedNames: List<String>,
    val errors: List<String>,
    val overflowSkipped: Int = 0,
)

private fun queryDisplayMeta(resolver: ContentResolver, uri: Uri, fallbackName: String): Pair<String, Long> = runCatching {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val name = if (!cursor.isNull(0)) cursor.getString(0)?.take(150).orEmpty() else ""
            val size = if (!cursor.isNull(1)) cursor.getLong(1).coerceAtLeast(0L) else 0L
            name.ifBlank { fallbackName } to size
        } else fallbackName to 0L
    } ?: (fallbackName to 0L)
}.getOrDefault(fallbackName to 0L)

private fun readChatTextAttachment(resolver: ContentResolver, uri: Uri): Result<ImportedTextFile> = runCatching {
    val (name, reportedSize) = queryDisplayMeta(resolver, uri, "文本文件")
    validateAttachmentSize(reportedSize, CHAT_TEXT_MAX_BYTES.toLong(), "文本文件")?.let { error(it) }
    val bytes = resolver.openInputStream(uri)?.use { stream ->
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            out.write(buffer, 0, read)
            if (out.size() > CHAT_TEXT_MAX_BYTES) {
                error("文本文件体积超过 ${formatByteSize(CHAT_TEXT_MAX_BYTES.toLong())} 上限，请拆分后导入。")
            }
        }
        out.toByteArray()
    } ?: error("无法读取所选文本文件，请检查文件读取权限。")
    val decoded = decodeTextSmart(bytes).trim()
    if (decoded.isEmpty()) error("所选文本文件内容为空。")
    val truncated = decoded.length > CHAT_TEXT_MAX_CHARS
    ImportedTextFile(
        name = name,
        content = decoded.take(CHAT_TEXT_MAX_CHARS),
        sizeBytes = bytes.size.toLong(),
        truncated = truncated,
    )
}

private fun prepareChatImageAttachment(resolver: ContentResolver, uri: Uri): Result<DraftImage> = runCatching {
    val (name, reportedSize) = queryDisplayMeta(resolver, uri, "会话图片")
    validateAttachmentSize(reportedSize, CHAT_IMAGE_MAX_BYTES.toLong(), "图片")?.let { error(it) }
    val bytes = resolver.openInputStream(uri)?.use(::readBoundedChatImage)
        ?: error("无法读取所选图片文件，请检查文件读取权限。")
    check(bytes.isNotEmpty()) { "所选图片文件为空。" }
    DraftImage(uri = uri.toString(), name = name, sizeBytes = bytes.size.toLong())
}

private fun queryAssetLength(resolver: ContentResolver, uri: Uri): Long = runCatching {
    resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.coerceAtLeast(0L) } ?: 0L
}.getOrDefault(0L)

private fun readVideoDurationMillis(resolver: ContentResolver, uri: Uri): Long {
    val retriever = MediaMetadataRetriever()
    return try {
        val pfd = resolver.openFileDescriptor(uri, "r") ?: return 0L
        pfd.use {
            retriever.setDataSource(it.fileDescriptor)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        }
    } catch (_: Throwable) {
        0L
    } finally {
        runCatching { retriever.release() }
    }
}

private fun prepareChatVideoAttachment(resolver: ContentResolver, uri: Uri, mime: String): Result<DraftAttachment> = runCatching {
    val (name, reportedSize) = queryDisplayMeta(resolver, uri, "会话视频")
    val effectiveSize = if (reportedSize > 0L) reportedSize else queryAssetLength(resolver, uri)
    validateAttachmentSize(effectiveSize, CHAT_VIDEO_MAX_BYTES, "视频")?.let { error(it) }
    resolver.openFileDescriptor(uri, "r")?.use { } ?: error("无法读取所选视频文件，请检查文件读取权限。")
    val durationMs = readVideoDurationMillis(resolver, uri)
    DraftAttachment(
        uri = uri.toString(),
        name = name,
        mimeType = mime.ifBlank { "video/*" },
        sizeBytes = effectiveSize,
        kind = ChatAttachmentKind.VIDEO,
        durationMs = durationMs,
    )
}

private fun prepareChatBinaryFileAttachment(resolver: ContentResolver, uri: Uri, mime: String): Result<DraftAttachment> = runCatching {
    val (name, reportedSize) = queryDisplayMeta(resolver, uri, "会话文件")
    val effectiveSize = if (reportedSize > 0L) reportedSize else queryAssetLength(resolver, uri)
    validateAttachmentSize(effectiveSize, CHAT_FILE_MAX_BYTES, "文件")?.let { error(it) }
    resolver.openInputStream(uri)?.use { stream ->
        val probe = ByteArray(1)
        stream.read(probe)
    } ?: error("无法读取所选文件，请检查文件读取权限。")
    DraftAttachment(
        uri = uri.toString(),
        name = name,
        mimeType = mime.ifBlank { "application/octet-stream" },
        sizeBytes = effectiveSize,
        kind = ChatAttachmentKind.FILE,
    )
}

private fun importPickedUris(
    context: android.content.Context,
    uris: List<Uri>,
    forcedKind: ChatAttachmentKind?,
    maxItems: Int = CHAT_MAX_ATTACHMENTS_PER_MESSAGE,
): PickedImportOutcome {
    val resolver = context.contentResolver
    val items = mutableListOf<DraftAttachment>()
    val truncated = mutableListOf<String>()
    val errors = mutableListOf<String>()
    var overflowSkipped = 0
    for ((index, uri) in uris.withIndex()) {
        if (items.size >= maxItems) {
            overflowSkipped = uris.size - index
            break
        }
        val mime = resolver.getType(uri).orEmpty()
        val (name, reportedSize) = queryDisplayMeta(resolver, uri, "附件")
        val kind = forcedKind ?: classifyChatAttachment(mime, name)
        when (kind) {
            ChatAttachmentKind.IMAGE -> prepareChatImageAttachment(resolver, uri)
                .onSuccess { img ->
                    items += DraftAttachment(
                        uri = img.uri,
                        name = img.name,
                        mimeType = mime.ifBlank { "image/*" },
                        sizeBytes = img.sizeBytes,
                        kind = ChatAttachmentKind.IMAGE,
                    )
                }.onFailure { errors += (it.message ?: "未能读取所选图片") }
            ChatAttachmentKind.VIDEO -> prepareChatVideoAttachment(resolver, uri, mime)
                .onSuccess { items += it }
                .onFailure { errors += (it.message ?: "未能读取所选视频") }
            ChatAttachmentKind.FILE -> {
                if (isChatDocumentCandidate(mime, name)) {
                    importChatDocumentAttachment(context, uri, mime, name, reportedSize)
                        .onSuccess { imported ->
                            items += imported.primary
                            items += imported.visualPages
                            errors += imported.notices
                            if (imported.primary.textTruncated) truncated += imported.primary.name
                        }.onFailure { errors += (it.message ?: "未能读取所选文档") }
                } else if (isChatTextFileCandidate(mime, name)) {
                    readChatTextAttachment(resolver, uri)
                        .onSuccess { imported ->
                            items += DraftAttachment(
                                uri = uri.toString(),
                                name = imported.name,
                                mimeType = mime.ifBlank { "text/plain" },
                                sizeBytes = imported.sizeBytes,
                                kind = ChatAttachmentKind.FILE,
                                textContent = imported.content,
                                textTruncated = imported.truncated,
                            )
                            if (imported.truncated) truncated += imported.name
                        }.onFailure { errors += (it.message ?: "未能读取所选文本文件") }
                } else {
                    prepareChatBinaryFileAttachment(resolver, uri, mime)
                        .onSuccess { items += it }
                        .onFailure { errors += (it.message ?: "未能读取所选文件") }
                }
            }
        }
    }
    return PickedImportOutcome(items, truncated, errors, overflowSkipped)
}

private fun openMediaEntryWithSystem(context: android.content.Context, item: Entry, fallbackMime: String, model: WorkbenchModel) {
    val meta = decodeChatMediaMeta(item.day)
    val mime = meta?.mimeType?.takeIf { it.isNotBlank() } ?: fallbackMime
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(item.body.toUri(), mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        model.notify("无法打开该文件，请检查系统是否安装对应查看应用。")
    }
}

@Composable
private fun ChatVideoCard(item: Entry, onOpen: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val meta = remember(item.day) { decodeChatMediaMeta(item.day) }
    val thumb by produceState<Bitmap?>(null, item.id) {
        value = withContext(Dispatchers.IO) {
            runCatching { decodeVideoThumbnail(resolver, item.body.toUri()) }.getOrNull()
        }
    }
    Column(
        Modifier.clip(MaterialTheme.shapes.small).actionFeedback(label = "打开视频", action = onOpen),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.sizeIn(minWidth = 140.dp, minHeight = 96.dp, maxWidth = 225.dp, maxHeight = 160.dp)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    remember(bmp) { bmp.asImageBitmap() },
                    item.title,
                    Modifier.fillMaxWidth().heightIn(max = 160.dp),
                    contentScale = ContentScale.Crop,
                )
            }
            Box(
                Modifier.size(36.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.58f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.PlayArrow, "播放视频", Modifier.size(22.dp), tint = Color.White)
            }
        }
        val info = listOfNotNull(
            item.title.ifBlank { "会话视频" },
            meta?.durationMs?.let(::formatMediaDuration)?.takeIf { it.isNotEmpty() },
            meta?.sizeBytes?.takeIf { it > 0L }?.let(::formatByteSize),
            "仅本机",
        ).joinToString(" · ")
        Muted(info, small = true)
    }
}

@Composable
private fun ChatFileCard(item: Entry, onOpen: () -> Unit) {
    val meta = remember(item.day) { decodeChatMediaMeta(item.day) }
    Row(
        Modifier.clip(MaterialTheme.shapes.small)
            .actionFeedback(label = "打开文件", action = onOpen)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(AppIcons.AttachFile, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.title.ifBlank { "会话文件" }, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val info = listOfNotNull(
                meta?.sizeBytes?.takeIf { it > 0L }?.let(::formatByteSize),
                "仅本机",
            ).joinToString(" · ")
            if (info.isNotEmpty()) Muted(info, small = true)
        }
    }
}

@Composable
private fun ChatPhoto(item: Entry, onOpen: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var loadFailed by remember(item.id) { mutableStateOf(false) }
    val preview by produceState<android.graphics.Bitmap?>(null, item.id) {
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                decodeChatImage(resolver, item.body.toUri(), 520)
            }.getOrNull()
        }
        loadFailed = decoded == null
        value = decoded
    }
    Column(
        Modifier.clip(MaterialTheme.shapes.small).actionFeedback(label = "查看大图", action = onOpen),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val image = preview
        when {
            image != null -> Image(
                remember(image) { image.asImageBitmap() },
                item.title,
                Modifier.sizeIn(maxWidth = 225.dp, maxHeight = 190.dp).clip(MaterialTheme.shapes.small),
                contentScale = ContentScale.Fit,
            )
            loadFailed -> Muted("原图已失效或读取权限已撤销（点击查看详情）", small = true)
        }
        val tagLabel = item.chatPhotoScope()
        Muted("${item.title.ifBlank { "会话图片" }} · $tagLabel", small = true)
    }
}

@Composable
fun ProposalCard(item: Entry, model: WorkbenchModel) {
    val proposal = remember(item) { item.readAgentProposal() }
    if (proposal != null) {
        Panel {
            Text(proposal.approvalTitle, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Text(item.title)
            if (proposal.approvalDetail.isNotEmpty()) Muted(proposal.approvalDetail, small = true)
            when (item.tag) {
                "pending" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(onClick = { model.resolveProposal(item.id, true) }) {
                        Text(
                            when {
                                proposal.delete -> "确认删除"
                                proposal.complete == null -> "确认保存"
                                else -> "确认变更"
                            },
                        )
                    }
                    LinkButton(onClick = { model.resolveProposal(item.id, false) }) { Text("拒绝") }
                }
                "accepted" -> Muted("已确认", small = true)
                "undone" -> Muted("已撤销", small = true)
                "stale" -> Muted("原记录已变更，请重新发起。", small = true)
                "failed" -> Muted("执行失败，请检查时间后重新发起。", small = true)
                "disabled" -> Muted("权限未开启，未执行。", small = true)
                else -> Muted("已拒绝", small = true)
            }
        }
        return
    }
    val deviceProposal = remember(item) { item.readDeviceProposal() } ?: return
    Panel {
        Text(deviceProposal.approvalTitle, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Text(item.title)
        if (deviceProposal.approvalDetail.isNotEmpty()) Muted(deviceProposal.approvalDetail, small = true)
        when (item.tag) {
            "pending" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(onClick = { model.resolveProposal(item.id, true) }) {
                    Text("确认执行")
                }
                LinkButton(onClick = { model.resolveProposal(item.id, false) }) { Text("拒绝") }
            }
            "executing" -> Muted("已提交，结果待核实。若执行中断，请先检查目标应用。", small = true)
            "accepted" -> Muted("已确认执行", small = true)
            "stale" -> Muted("原通知已变化，请重新查看并确认回复。", small = true)
            "failed" -> Muted("执行失败，请核实后重新发起。", small = true)
            "disabled" -> Muted("权限未开启，未执行", small = true)
            else -> Muted("已拒绝", small = true)
        }
    }
}

@Composable
fun SessionsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val sending by model.sending.collectAsStateWithLifecycle()
    val sessions = snapshot[Kind.SESSION].sortedByDescending { it.updatedAt }
    var deleting by remember { mutableStateOf<Entry?>(null) }
    Page("会话历史", back = { nav.popBackStack() }, trailing = {
        ActionIcon(onClick = { model.newSession(); nav.popBackStack() }, enabled = !sending) { Icon(AppIcons.Add, "新建会话") }
    }) {
        if (sessions.isEmpty()) Empty(AppIcons.ChatBubbleOutline, "还没有会话", "发送第一条消息后，会话会保存在本机。")
        sessions.forEach { item ->
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        MenuRow(AppIcons.ChatBubbleOutline, item.title, formatTime(item.updatedAt)) {
                            model.setting("active_session", item.id)
                            nav.popBackStack()
                        }
                    }
                    ActionIcon(onClick = { deleting = item }, enabled = !sending) { Icon(AppIcons.DeleteOutline, "删除会话") }
                }
            }
        }
    }
    deleting?.let { item ->
        val memories = remember(snapshot, item.id) { snapshot.sessionMemories(item.id) }
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除会话？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("会话、消息和操作建议将被删除。已确认的私人记忆会保留，原有共享授权不变。")
                    if (memories.isNotEmpty()) {
                        Text("将解除 ${memories.size} 条记忆的来源关联。点按可查看或单独删除。")
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
                            itemsIndexed(memories, key = { _, memory -> memory.id }) { _, memory ->
                                MenuRow(AppIcons.Psychology, memory.title,
                                    if (memory.canShareMemory()) "API 已授权" else "API 未授权") {
                                    deleting = null
                                    nav.edit(Kind.MEMORY, memory)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                LinkButton(enabled = !sending && snapshot.find(item.id)?.kind == Kind.SESSION, onClick = {
                    model.delete(item)
                    deleting = null
                }) { Text("仅删除会话", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { LinkButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
fun ActivityScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val pending = snapshot.pending()
    val audit = snapshot[Kind.AUDIT].filterNot { it.tag == Kind.MEMORY.name }
    val receipts = snapshot[Kind.REMINDER]
    val upcoming = pendingReminders(snapshot, System.currentTimeMillis()).take(5)
    Page("通知与动态", back = { nav.popBackStack() }, trailing = {
        ActionIcon(onClick = { nav.navigate("reminder-settings") }) { Icon(AppIcons.NotificationsActive, "提醒设置") }
    }) {
        SectionTitle("提醒", action = "全部已读".takeIf { receipts.any { item -> !item.flag } }) { model.readAllReminders() }
        if (receipts.isEmpty()) Muted("暂无已触发的提醒。")
        receipts.take(40).forEach { item ->
            val parent = snapshot.find(item.parent)
            Panel {
                MenuRow(AppIcons.NotificationsNone, parent?.title ?: item.title,
                    listOfNotNull("未读".takeIf { !item.flag }, item.title, formatReminderTime(item.day)).joinToString(" · ")) {
                    model.readReminder(item.id)
                    if (parent != null) nav.edit(parent.kind, parent)
                }
            }
        }
        if (upcoming.isNotEmpty()) {
            SectionTitle("即将提醒")
            Panel {
                upcoming.forEach { plan ->
                    MenuRow(AppIcons.Schedule, plan.item.title, formatReminderTime(plan.localTime.toString())) { nav.edit(plan.item.kind, plan.item) }
                }
            }
        }
        snapshot[Kind.AUTOMATION_RUN].firstOrNull()?.let { latest ->
            SectionTitle("定时任务", "查看历史") { nav.navigate("automation-history") }
            Panel { MenuRow(AppIcons.Schedule, latest.title, formatTime(latest.createdAt)) { nav.openAutomationRun(latest.id) } }
        }
        SectionTitle("待确认")
        if (pending.isEmpty()) Empty(AppIcons.NotificationsNone, "暂无待确认建议", "需要你确认的操作会显示在这里。")
        pending.forEach { ProposalCard(it, model) }
        SectionTitle("执行记录")
        if (audit.isEmpty()) Muted("暂无执行记录")
        audit.take(40).forEach { item ->
            Panel {
                Text(item.title, fontWeight = FontWeight.SemiBold)
                Muted(listOf(item.body, formatTime(item.createdAt)).filter { it.isNotEmpty() }.joinToString(" · "), small = true)
            }
        }
    }
}

/**
 * 底部输入条右侧的声波 / 键盘双形态切换按钮（参考 Today）：
 * - 文字空稿态：轻点切换为「按住说话」模式；长按 ≥ 240ms 直接触发按住说话 + 上滑取消；
 * - 按住说话态：轻点切回文字输入并自动唤起键盘；
 * - 图标使用 Morphicons 生成的 VoiceMode（AudioLines ⇄ Keyboard）路径形变。
 */
@Composable
private fun VoiceModeToggleButton(
    sessionKey: String,
    voiceInputMode: Boolean,
    enabled: Boolean,
    latestVoiceInputMode: () -> Boolean,
    latestSending: () -> Boolean,
    latestVoicePhase: () -> VoicePhase,
    hasMicPermission: () -> Boolean,
    onTapEnterVoiceMode: () -> Unit,
    onTapExitVoiceMode: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onStartHoldVoice: () -> Boolean,
    onGestureChange: (VoiceHoldGesture) -> Unit,
    onFinishHoldVoice: () -> Unit,
    onCancelHoldVoice: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var buttonWindowTop by remember(sessionKey) { mutableFloatStateOf(0f) }
    val label = if (voiceInputMode) "切换为键盘输入" else "语音输入（轻点切按住说话，长按直接说话）"
    val iconTint = when {
        !enabled -> colors.onSurface.copy(alpha = 0.38f)
        voiceInputMode -> colors.onSurface
        else -> colors.primary
    }

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .onGloballyPositioned { buttonWindowTop = it.positionInWindow().y }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = label
                onClick(label = label) {
                    if (!enabled) return@onClick false
                    if (latestVoiceInputMode()) onTapExitVoiceMode() else onTapEnterVoiceMode()
                    true
                }
            }
            .pointerInput(sessionKey) {
                val cancelThresholdPx = 64.dp.toPx()
                val slopPx = 28.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val inVoiceMode = latestVoiceInputMode()
                    if (latestVoicePhase() != VoicePhase.IDLE) return@awaitEachGesture
                    if (!inVoiceMode && latestSending()) return@awaitEachGesture
                    down.consume()

                    if (inVoiceMode) {
                        var released = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) {
                                released = true
                                break
                            }
                        }
                        if (released) onTapExitVoiceMode()
                        return@awaitEachGesture
                    }

                    // 文字态：240ms 内松手视为轻点切入语音态；长按不松则直接启动按住说话
                    val startWindowY = buttonWindowTop + down.position.y
                    val tapResult = withTimeoutOrNull(240L) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                            val movedFar = (change.position - down.position).getDistance() > slopPx
                            change.consume()
                            if (!change.pressed) return@withTimeoutOrNull !movedFar
                        }
                    }
                    if (tapResult == true) {
                        onTapEnterVoiceMode()
                        return@awaitEachGesture
                    }
                    if (tapResult == false) {
                        return@awaitEachGesture
                    }

                    // 长按触发直接按住说话
                    if (!hasMicPermission()) {
                        onRequestMicPermission()
                        return@awaitEachGesture
                    }
                    if (!onStartHoldVoice()) return@awaitEachGesture

                    var gesture = VoiceHoldGesture.SEND
                    var finishedNormally = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val dragY = (buttonWindowTop + change.position.y) - startWindowY
                            val nextGesture = resolveVoiceHoldGesture(dragY, cancelThresholdPx)
                            if (nextGesture != gesture) {
                                gesture = nextGesture
                                onGestureChange(gesture)
                            }
                            change.consume()
                            if (!change.pressed) {
                                finishedNormally = true
                                break
                            }
                        }
                    } catch (e: CancellationException) {
                        onCancelHoldVoice()
                        throw e
                    }
                    if (!finishedNormally || gesture == VoiceHoldGesture.CANCEL) {
                        onCancelHoldVoice()
                    } else {
                        onFinishHoldVoice()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedAppIcon(
            motion = AppIconMotion.VoiceMode,
            active = voiceInputMode,
            description = label,
            tint = iconTint,
        )
    }
}

/** 将助手回复按自然段落渲染为 Compose AnnotatedString，隐藏多余 Markdown 符号并保留代码块与语义加粗。 */
private val replyUrlRegex = Regex("https?://[^\\s<>\"）)】\\]]+")

private fun AnnotatedString.Builder.appendReplyTextWithLinks(text: String, linkColor: androidx.compose.ui.graphics.Color) {
    var cursor = 0
    replyUrlRegex.findAll(text).forEach { match ->
        if (match.range.first > cursor) append(text.substring(cursor, match.range.first))
        val url = match.value.trimEnd('.', ',', ';', '，', '。', '；')
        val start = length
        withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) { append(url) }
        addLink(androidx.compose.ui.text.LinkAnnotation.Url(url), start, length)
        cursor = match.range.first + url.length
    }
    if (cursor < text.length) append(text.substring(cursor))
}

private fun buildAssistantReplyAnnotatedString(
    raw: String,
    colors: ColorScheme,
    linkColor: androidx.compose.ui.graphics.Color = colors.primary,
): AnnotatedString {
    val lines = parseAssistantReply(raw)
    val codeBg = colors.surfaceVariant.copy(alpha = 0.72f)
    val codeFg = colors.onSurfaceVariant
    return buildAnnotatedString {
        lines.forEachIndexed { idx, line ->
            if (idx > 0) append('\n')
            when (line.kind) {
                ReplyLineKind.BLANK -> Unit
                ReplyLineKind.CODE -> {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.5.sp, background = codeBg, color = codeFg)) {
                        line.spans.forEach { append(it.text) }
                    }
                }
                ReplyLineKind.HEADING -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)) {
                        line.spans.forEach { span ->
                            when (span.kind) {
                                ReplySpanKind.CODE -> withStyle(
                                    SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.5.sp, background = codeBg, color = codeFg),
                                ) { append(span.text) }
                                ReplySpanKind.STRIKE -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                                    append(span.text)
                                }
                                else -> appendReplyTextWithLinks(span.text, linkColor)
                            }
                        }
                    }
                }
                ReplyLineKind.PARAGRAPH -> {
                    line.spans.forEach { span ->
                        when (span.kind) {
                            ReplySpanKind.NORMAL -> appendReplyTextWithLinks(span.text, linkColor)
                            ReplySpanKind.BOLD -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                                appendReplyTextWithLinks(span.text, linkColor)
                            }
                            ReplySpanKind.CODE -> withStyle(
                                SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.5.sp, background = codeBg, color = codeFg),
                            ) { append(span.text) }
                            ReplySpanKind.STRIKE -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                                append(span.text)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 语音输入期间铺满底部手势区并向上漫射的多层环境光效（参考 Today）：
 * - 说话态：通透冰蓝 / 靛蓝紫三层弥散柔光，随真实麦克风音量轻微呼吸扩散；
 * - 上滑取消态：平滑过渡为柔和绯红 / 珊瑚红弥散光效；
 * - 遵循系统减少动画设置（ValueAnimator.areAnimatorsEnabled()）。
 */
@Composable
private fun VoiceAmbientGlowBackdrop(
    visible: Boolean,
    isCancel: Boolean,
    amplitude: Float,
    bottomSpace: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val animEnabled = remember { ValueAnimator.areAnimatorsEnabled() }

    val visibilityAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(if (visible) 190 else 150),
        label = "voiceGlowAlpha",
    )
    if (visibilityAlpha <= 0.005f) return

    val smoothAmp by animateFloatAsState(
        targetValue = amplitude.coerceIn(0f, 1f),
        animationSpec = tween(if (animEnabled) 90 else 0),
        label = "voiceGlowAmp",
    )

    val glowPhase = if (animEnabled) {
        val transition = rememberInfiniteTransition(label = "voiceAmbientGlow")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "glowRadians",
        ).value
    } else {
        0f
    }

    val coreColor by animateColorAsState(
        targetValue = when {
            isCancel && isDark -> Color(0xFFE84C62)
            isCancel -> Color(0xFFFF6477)
            isDark -> Color(0xFFD1D1D6)
            else -> Color(0xFF8E8E93)
        },
        animationSpec = tween(160),
        label = "voiceGlowCore",
    )
    val leftAccent by animateColorAsState(
        targetValue = when {
            isCancel && isDark -> Color(0xFFFF7A88)
            isCancel -> Color(0xFFFF939E)
            isDark -> Color(0xFFF2B65A)
            else -> Color(0xFFE8A33D)
        },
        animationSpec = tween(160),
        label = "voiceGlowLeft",
    )
    val rightAccent by animateColorAsState(
        targetValue = when {
            isCancel && isDark -> Color(0xFFD93F57)
            isCancel -> Color(0xFFFF788A)
            isDark -> Color(0xFFA1A1AA)
            else -> Color(0xFFC7C7CC)
        },
        animationSpec = tween(160),
        label = "voiceGlowRight",
    )

    Box(
        modifier = modifier.drawBehind {
            val topOverflow = 72.dp.toPx()
            val bottomSpacePx = bottomSpace.toPx()
            val capsuleCenterY = (size.height - bottomSpacePx - 33.dp.toPx()).coerceIn(size.height * 0.25f, size.height * 0.72f)
            val breath = if (animEnabled) 0.5f + 0.5f * sin(glowPhase).toFloat() else 0.5f
            val intensity = (0.92f + 0.26f * smoothAmp + 0.08f * breath) * visibilityAlpha
            val baseAlpha = (if (isCancel) (if (isDark) 0.48f else 0.40f) else (if (isDark) 0.28f else 0.24f)) * visibilityAlpha

            // 1) 底部全幅无边界柔和垂直水光幕（铺满胶囊下方至底部手势条，向上自然羽化至透明）
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Transparent,
                        0.28f to coreColor.copy(alpha = (baseAlpha * 0.24f).coerceIn(0f, 1f)),
                        0.60f to coreColor.copy(alpha = (baseAlpha * 0.78f).coerceIn(0f, 1f)),
                        0.84f to leftAccent.copy(alpha = (baseAlpha * 0.96f).coerceIn(0f, 1f)),
                        1.0f to coreColor.copy(alpha = (baseAlpha * 1.08f).coerceIn(0f, 1f)),
                    ),
                    startY = -topOverflow,
                    endY = size.height,
                ),
                topLeft = Offset(0f, -topOverflow),
                size = Size(size.width, size.height + topOverflow),
            )

            // 2) 胶囊居中宽椭圆无边界主光团（向四周及底部手势区平滑漫射）
            val mainCenter = Offset(size.width / 2f, capsuleCenterY + 20.dp.toPx())
            val mainRadius = maxOf(size.width * 0.48f, 168.dp.toPx()) * (0.94f + 0.16f * smoothAmp + 0.04f * breath)
            scale(scaleX = 1.48f, scaleY = 0.94f, pivot = mainCenter) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to coreColor.copy(alpha = ((if (isDark) 0.54f else 0.46f) * intensity).coerceIn(0f, 0.82f)),
                            0.42f to coreColor.copy(alpha = ((if (isDark) 0.28f else 0.24f) * intensity).coerceIn(0f, 0.55f)),
                            0.76f to leftAccent.copy(alpha = ((if (isDark) 0.10f else 0.09f) * intensity).coerceIn(0f, 0.25f)),
                            1.0f to Color.Transparent,
                        ),
                        center = mainCenter,
                        radius = mainRadius,
                    ),
                    radius = mainRadius,
                    center = mainCenter,
                )
            }

            // 3) 左右对称双色流动柔光（香槟琥珀 + 极简钛银；取消态柔和珊瑚红），完全无硬边
            val driftX = if (animEnabled) size.width * 0.055f * sin(glowPhase).toFloat() else 0f
            val driftY = if (animEnabled) 7.dp.toPx() * cos(glowPhase).toFloat() else 0f
            val sideRadius = maxOf(size.width * 0.38f, 134.dp.toPx()) * (0.95f + 0.14f * smoothAmp)

            val leftCenter = Offset(size.width * 0.24f + driftX, capsuleCenterY + 36.dp.toPx() + driftY)
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to leftAccent.copy(alpha = ((if (isDark) 0.46f else 0.42f) * intensity).coerceIn(0f, 0.72f)),
                        0.52f to leftAccent.copy(alpha = ((if (isDark) 0.18f else 0.16f) * intensity).coerceIn(0f, 0.40f)),
                        1.0f to Color.Transparent,
                    ),
                    center = leftCenter,
                    radius = sideRadius,
                ),
                radius = sideRadius,
                center = leftCenter,
            )

            val rightCenter = Offset(size.width * 0.76f - driftX, capsuleCenterY + 32.dp.toPx() - driftY)
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to rightAccent.copy(alpha = ((if (isDark) 0.44f else 0.38f) * intensity).coerceIn(0f, 0.68f)),
                        0.52f to rightAccent.copy(alpha = ((if (isDark) 0.16f else 0.14f) * intensity).coerceIn(0f, 0.36f)),
                        1.0f to Color.Transparent,
                    ),
                    center = rightCenter,
                    radius = sideRadius,
                ),
                radius = sideRadius,
                center = rightCenter,
            )
        },
    )
}

/**
 * 录音与识别期间原地亮起的极简动态声波胶囊：
 * - 说话态：黑白钛金/柔和香槟琥珀渐变 + 无边界柔和发光底座 + 19 根钟形包络实时律动竖柱；
 * - 上滑取消态：平滑过渡为柔和警示红渐变与红色柔光；
 * - 遵循系统减少动画设置（ValueAnimator.areAnimatorsEnabled()）。
 */
@Composable
private fun VoiceWaveformCapsule(
    phase: VoicePhase,
    gesture: VoiceHoldGesture,
    amplitude: Float,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val hc = hcColors
    val isDark = colors.surface.luminance() < 0.5f
    val isCancel = phase == VoicePhase.LISTENING && gesture == VoiceHoldGesture.CANCEL
    val animEnabled = remember { ValueAnimator.areAnimatorsEnabled() }

    val startBg by animateColorAsState(
        targetValue = when {
            isCancel -> colors.errorContainer
            isDark -> Color(0xFF242426).copy(alpha = 0.94f)
            else -> Color(0xFFF5F5F7)
        },
        animationSpec = tween(150),
        label = "voiceCapsuleStart",
    )
    val midBg by animateColorAsState(
        targetValue = when {
            isCancel && isDark -> Color(0xFF6B2432)
            isCancel -> Color(0xFFFFD8DD)
            isDark -> Color(0xFF2C2C2E)
            else -> Color(0xFFFFFFFF)
        },
        animationSpec = tween(150),
        label = "voiceCapsuleMid",
    )
    val endBg by animateColorAsState(
        targetValue = when {
            isCancel -> colors.error.copy(alpha = 0.26f).compositeOver(colors.errorContainer)
            isDark -> Color(0xFF332D26)
            else -> Color(0xFFFAF3E8)
        },
        animationSpec = tween(150),
        label = "voiceCapsuleEnd",
    )
    val haloColor by animateColorAsState(
        targetValue = when {
            isCancel -> Color(0xFFFF5C70)
            isDark -> Color(0xFFE8E8ED)
            else -> Color(0xFF8E8E93)
        },
        animationSpec = tween(150),
        label = "voiceCapsuleHalo",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isCancel -> colors.error.copy(alpha = 0.52f)
            isDark -> Color.White.copy(alpha = 0.24f)
            else -> Color.Black.copy(alpha = 0.08f)
        },
        animationSpec = tween(150),
        label = "voiceCapsuleBorder",
    )
    val barColor by animateColorAsState(
        targetValue = when {
            isCancel -> colors.error.copy(alpha = 0.92f)
            isDark -> Color.White.copy(alpha = 0.92f)
            else -> Color(0xFF1C1C1E).copy(alpha = 0.90f)
        },
        animationSpec = tween(150),
        label = "voiceWaveColor",
    )

    val smoothAmp by animateFloatAsState(
        targetValue = amplitude.coerceIn(0f, 1f),
        animationSpec = tween(if (animEnabled) 70 else 0),
        label = "voiceAmp",
    )

    val wavePhase = if (animEnabled) {
        val transition = rememberInfiniteTransition(label = "voiceWavePhase")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (phase == VoicePhase.PROCESSING) 1300 else 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "phaseRadians",
        ).value
    } else {
        0f
    }

    Surface(
        modifier = modifier.drawBehind {
            // 无硬边柔光扩散晕（宽椭圆径向渐变，避免硬圆角套框）
            val center = Offset(size.width / 2f, size.height / 2f + 4.dp.toPx())
            val glowR = maxOf(size.width * 0.46f, 132.dp.toPx()) * (0.96f + 0.10f * smoothAmp)
            scale(scaleX = 1.18f, scaleY = 0.58f, pivot = center) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to haloColor.copy(alpha = ((if (isDark) 0.46f else 0.36f) + 0.14f * smoothAmp).coerceIn(0f, 0.72f)),
                            0.55f to haloColor.copy(alpha = ((if (isDark) 0.18f else 0.15f) + 0.08f * smoothAmp).coerceIn(0f, 0.38f)),
                            1.0f to Color.Transparent,
                        ),
                        center = center,
                        radius = glowR,
                    ),
                    radius = glowR,
                    center = center,
                )
            }
        },
        shape = RoundedCornerShape(28.dp),
        color = colors.surface,
        shadowElevation = 6.dp,
        border = BorderStroke(1.2.dp, borderColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.horizontalGradient(listOf(startBg, midBg, endBg))),
            contentAlignment = Alignment.Center,
        ) {
            if (phase == VoicePhase.PROCESSING) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Canvas(Modifier.width(42.dp).height(18.dp)) {
                        val dotCount = 5
                        val barW = 3.dp.toPx()
                        val gap = 5.dp.toPx()
                        val totalW = dotCount * barW + (dotCount - 1) * gap
                        val startX = (size.width - totalW) / 2f
                        for (i in 0 until dotCount) {
                            val pulse = if (animEnabled) {
                                0.5f + 0.5f * sin(wavePhase - i * 0.7f).toFloat()
                            } else {
                                0.55f
                            }
                            val h = (4.dp.toPx() + 9.dp.toPx() * pulse).coerceAtMost(size.height)
                            val x = startX + i * (barW + gap)
                            val y = (size.height - h) / 2f
                            drawRoundRect(
                                color = barColor.copy(alpha = 0.55f + 0.35f * pulse),
                                topLeft = Offset(x, y),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                            )
                        }
                    }
                    Text(
                        text = "正在识别…",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isCancel) colors.error else hc.label,
                    )
                }
            } else {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                        .padding(horizontal = 24.dp),
                ) {
                    val barCount = 19
                    val barW = 3.dp.toPx()
                    val gap = 5.5.dp.toPx()
                    val totalW = barCount * barW + (barCount - 1) * gap
                    val startX = (size.width - totalW) / 2f
                    val centerIdx = (barCount - 1) / 2f
                    val minH = 5.dp.toPx()
                    val maxH = size.height

                    for (i in 0 until barCount) {
                        val dist = kotlin.math.abs(i - centerIdx) / centerIdx // 0 居中 .. 1 两端
                        val envelope = (1f - dist * dist * 0.72f).coerceIn(0.24f, 1f)
                        val wave = if (animEnabled) {
                            val harmonic = 0.5f + 0.5f * sin(wavePhase * 1.4f + i * 0.58f).toFloat()
                            val secondary = 0.5f + 0.5f * sin(-wavePhase * 0.9f + i * 1.05f).toFloat()
                            harmonic * 0.65f + secondary * 0.35f
                        } else {
                            0.55f
                        }
                        val idleBreath = if (animEnabled) 0.16f + 0.16f * wave else 0.20f
                        val energy = (idleBreath + smoothAmp * (0.44f + 0.56f * wave)) * envelope
                        val h = (minH + (maxH - minH) * energy.coerceIn(0f, 1f)).coerceIn(minH, maxH)
                        val x = startX + i * (barW + gap)
                        val y = (size.height - h) / 2f
                        drawRoundRect(
                            color = barColor.copy(alpha = (0.50f + 0.48f * envelope).coerceIn(0.42f, 0.98f)),
                            topLeft = Offset(x, y),
                            size = Size(barW, h),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 「智能搜索」小胶囊键（形态参考 Windows AgentView `agent-smart-search`，设计与配色参考 DeepSeek 输入条）：
 * 36dp 高胶囊 + 14dp 地球仪 + 12sp 文字，靠左与附件键 8dp 间距；
 * 关=透明底细灰描边正常字色（公共系统默认），开=浅蓝底蓝字蓝描边（供应商服务端，亮 #2B5CE6 / 暗 #6EA8FF）；
 * 切换时子午线 scaleX 转体 0.44s（1→.18→1.2→1）、色彩 180ms 渐变；不支持置灰、点击如实回退公共。
 * 系统减少动画时全部直达终态。
 */
@Composable
private fun SmartSearchCapsule(
    hostedOn: Boolean,
    supported: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val blue = if (dark) Color(0xFF6EA8FF) else Color(0xFF2B5CE6)
    val duration = if (ValueAnimator.areAnimatorsEnabled()) 180 else 0
    val bg by animateColorAsState(
        if (hostedOn) blue.copy(alpha = if (dark) 0.20f else 0.10f) else Color.Transparent,
        tween(duration),
        label = "智能搜索底色",
    )
    val fg by animateColorAsState(
        when {
            !supported -> hc.secondaryLabel
            hostedOn -> blue
            else -> hc.label
        },
        tween(duration),
        label = "智能搜索文字",
    )
    val borderColor by animateColorAsState(
        if (hostedOn) Color.Transparent else hc.secondaryLabel.copy(alpha = 0.35f),
        tween(duration),
        label = "智能搜索描边",
    )
    Row(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(bg)
            .border(BorderStroke(1.dp, borderColor), CircleShape)
            .actionFeedback(
                role = Role.Tab,
                label = if (hostedOn) "关闭智能搜索，回到公共默认" else "开启智能搜索（供应商服务端）",
            ) { onToggle() }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SmartSearchGlobe(hostedOn, fg, 14.dp)
        Text(
            text = "智能搜索",
            fontSize = 12.sp,
            fontWeight = if (hostedOn) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

/** 地球仪图标（圆 + 赤道 + 子午线椭圆），切换时子午线转体动画，同 Windows agent-globe-turn。 */
@Composable
private fun SmartSearchGlobe(active: Boolean, tint: Color, iconSize: Dp = 15.dp) {
    val animated = ValueAnimator.areAnimatorsEnabled()
    val meridian = remember { Animatable(1f) }
    val firstComposition = remember { mutableStateOf(true) }
    LaunchedEffect(active) {
        if (firstComposition.value) {
            firstComposition.value = false
            return@LaunchedEffect
        }
        if (!animated) {
            meridian.snapTo(1f)
            return@LaunchedEffect
        }
        meridian.snapTo(1f)
        meridian.animateTo(
            1f,
            keyframes {
                durationMillis = 440
                1f at 0
                0.18f at 189 using FastOutSlowInEasing
                1.2f at 326 using FastOutSlowInEasing
                1f at 440
            },
        )
    }
    Canvas(Modifier.size(iconSize)) {
        val s = size.width / 24f
        val stroke = 1.8f * s
        val c = center
        drawCircle(tint, radius = 9.5f * s, center = c, style = Stroke(stroke))
        drawLine(tint, Offset(c.x - 9.5f * s, c.y), Offset(c.x + 9.5f * s, c.y), stroke)
        val rx = 4.5f * s * meridian.value
        drawOval(
            tint,
            topLeft = Offset(c.x - rx, c.y - 9.5f * s),
            size = Size(rx * 2f, 19f * s),
            style = Stroke(stroke),
        )
    }
}
