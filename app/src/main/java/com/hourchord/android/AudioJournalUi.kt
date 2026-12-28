package com.hourchord.android

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import kotlinx.coroutines.delay

@Composable
internal fun AudioJournalScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val context = LocalContext.current
    val hc = hcColors
    val isRecording by AudioJournalState.recording.collectAsStateWithLifecycle()
    val startedAt by AudioJournalState.startedAt.collectAsStateWithLifecycle()
    val level by AudioJournalState.level.collectAsStateWithLifecycle()
    val serviceError by AudioJournalState.error.collectAsStateWithLifecycle()
    val transcribingId by model.audioTranscribingId.collectAsStateWithLifecycle()

    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumeTick++
        onPauseOrDispose {}
    }

    val micGranted = remember(resumeTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val micEnabled = micGranted && !snapshot.isAppPermissionLocallyDisabled(PERM_KEY_MICROPHONE)
    val overlayGranted = remember(resumeTick) { OverlayAccess.granted(context) }
    val overlayEnabled = overlayGranted && !snapshot.isAppPermissionLocallyDisabled(PERM_KEY_OVERLAY_WINDOW)
    val overlaySwitchOn = snapshot.option(AUDIO_JOURNAL_OVERLAY_OPTION) == "on"

    var elapsedMs by remember(isRecording, startedAt) { mutableLongStateOf(0L) }
    LaunchedEffect(isRecording, startedAt) {
        if (!isRecording) {
            elapsedMs = 0L
        } else {
            while (true) {
                elapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                delay(250L)
            }
        }
    }

    var showMicModal by remember { mutableStateOf(false) }
    var micModalForSettings by remember { mutableStateOf(false) }
    var showOverlayModal by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<Entry?>(null) }

    var playingEntryId by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    fun stopLocalPlayer() {
        runCatching {
            player?.stop()
            player?.release()
        }
        player = null
        playingEntryId = null
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { player?.release() }
            player = null
        }
    }

    LaunchedEffect(serviceError) {
        val msg = serviceError ?: return@LaunchedEffect
        model.notify(msg)
        AudioJournalState.postError(null)
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        resumeTick++
        if (granted) {
            model.setAppPermissionEnabled(PERM_KEY_MICROPHONE, true)
            AudioJournalService.startRecording(context)
        } else {
            micModalForSettings = true
            showMicModal = true
        }
    }

    val startRecordingAction: () -> Unit = {
        val notifMissing = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        when {
            !micGranted -> {
                micModalForSettings = false
                showMicModal = true
            }
            snapshot.isAppPermissionLocallyDisabled(PERM_KEY_MICROPHONE) -> {
                model.setAppPermissionEnabled(PERM_KEY_MICROPHONE, true)
                if (notifMissing) model.notify("提示：通知权限未开启，后台录音状态条可能不显示")
                AudioJournalService.startRecording(context)
            }
            else -> {
                if (notifMissing) model.notify("提示：通知权限未开启，后台录音状态条可能不显示")
                AudioJournalService.startRecording(context)
            }
        }
    }

    val audioEntries = remember(snapshot.entries) {
        snapshot[Kind.JOURNAL]
            .filter { it.tag.startsWith(AUDIO_JOURNAL_TAG_PREFIX) }
            .sortedByDescending { it.createdAt }
    }

    ListPage("录音笔记", "本机 WAV 录音 · 支持悬浮条与离线转写", back = { nav.popBackStack() }) {
        item(key = "recorder-panel") {
            Panel {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (isRecording) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(hc.error),
                            )
                        }
                        Text(
                            text = if (isRecording) formatAudioDuration(elapsedMs) else "00:00",
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                            color = hc.label,
                        )
                    }

                    Muted(
                        when {
                            isRecording -> "正在录音中（音量 ${(level * 100).toInt()}%）· 最长 30 分钟"
                            !micEnabled -> "麦克风未授权或已在应用内停用，点击开始会先弹出授权说明"
                            else -> "录音保存在本机私有目录，可随时播放或离线转写为文字"
                        },
                        small = true,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (isRecording) {
                            PrimaryButton(
                                onClick = { AudioJournalService.stopRecording(context) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(AppIcons.StopCircle, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("停止并保存")
                            }
                        } else {
                            PrimaryButton(
                                onClick = startRecordingAction,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(AppIcons.Mic, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("开始录音")
                            }
                        }
                    }
                }
            }
        }

        item(key = "overlay-switch") {
            GroupedPanel {
                SettingsSwitch(
                    title = "显示悬浮控制条",
                    detail = if (overlayEnabled) {
                        "录音期间在其他应用上方显示可拖动计时与停止悬浮条"
                    } else if (overlayGranted) {
                        "已在「应用权限」停用悬浮窗，打开会先恢复应用内开关"
                    } else {
                        "需要开启系统「悬浮窗」权限（不开启仍可在页面内正常录音）"
                    },
                    checked = overlaySwitchOn && overlayEnabled,
                    change = { next ->
                        if (!next) {
                            model.setting(AUDIO_JOURNAL_OVERLAY_OPTION, "off")
                            AudioJournalService.refreshOverlay(context)
                        } else if (!overlayGranted) {
                            showOverlayModal = true
                        } else {
                            model.setAppPermissionEnabled(PERM_KEY_OVERLAY_WINDOW, true)
                            model.setting(AUDIO_JOURNAL_OVERLAY_OPTION, "on")
                            AudioJournalService.refreshOverlay(context)
                        }
                    },
                )
            }
        }

        item(key = "recordings-title") {
            SectionTitle("录音记录（${audioEntries.size}）")
        }

        if (audioEntries.isEmpty()) {
            item(key = "recordings-empty") {
                Empty(
                    icon = AppIcons.Mic,
                    title = "还没有录音笔记",
                    detail = "点击上方「开始录音」即可录制并保存为本机日记，支持离线语音转写。",
                )
            }
        } else {
            items(audioEntries, key = { it.id }) { item ->
                val isPlayingThis = playingEntryId == item.id
                val isTranscribing = transcribingId == item.id
                val file = remember(item.tag) { audioJournalFile(context, item.tag) }
                Panel {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(AppIcons.Mic, null, Modifier.size(18.dp), tint = hc.brand)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(item.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                                Muted("${item.day} · ${formatTime(item.createdAt)}", small = true)
                            }
                        }
                        if (item.body.isNotBlank()) {
                            Text(item.body, fontSize = 13.sp, lineHeight = 19.sp, color = hc.label)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlineButton(
                                onClick = {
                                    if (isPlayingThis) {
                                        stopLocalPlayer()
                                    } else {
                                        stopLocalPlayer()
                                        if (file == null || !file.exists()) {
                                            model.notify("音频文件不存在或已被移除")
                                        } else {
                                            runCatching {
                                                MediaPlayer().apply {
                                                    setDataSource(file.absolutePath)
                                                    setOnCompletionListener { stopLocalPlayer() }
                                                    prepare()
                                                    start()
                                                    player = this
                                                    playingEntryId = item.id
                                                }
                                            }.onFailure {
                                                stopLocalPlayer()
                                                model.notify("无法播放此录音文件")
                                            }
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(if (isPlayingThis) AppIcons.Stop else AppIcons.PlayArrow, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (isPlayingThis) "停止" else "播放", fontSize = 12.sp)
                            }
                            TonalButton(
                                onClick = { model.transcribeAudioJournal(item) },
                                enabled = !isTranscribing,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(if (isTranscribing) "转写中…" else "转写", fontSize = 12.sp)
                            }
                            Spacer(Modifier.weight(1f))
                            LinkButton(
                                onClick = { pendingDelete = item },
                                contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
                            ) {
                                Text("删除", fontSize = 12.sp, color = hc.error)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showMicModal) {
        PermissionModalDialog(
            spec = AppPermissionModals.microphone(forSettings = micModalForSettings),
            onConfirm = {
                showMicModal = false
                if (micModalForSettings) {
                    openAppPermissionSettings(context)
                } else {
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            onDismiss = { showMicModal = false },
        )
    }

    if (showOverlayModal) {
        PermissionModalDialog(
            spec = AppPermissionModals.overlayWindow(),
            onConfirm = {
                showOverlayModal = false
                model.setAppPermissionEnabled(PERM_KEY_OVERLAY_WINDOW, true)
                model.setting(AUDIO_JOURNAL_OVERLAY_OPTION, "on")
                runCatching { context.startActivity(OverlayAccess.settingsIntent(context)) }
            },
            onDismiss = { showOverlayModal = false },
        )
    }

    pendingDelete?.let { item ->
        ConfirmDelete(
            item = item,
            dismiss = { pendingDelete = null },
        ) {
            if (playingEntryId == item.id) stopLocalPlayer()
            model.delete(item)
            pendingDelete = null
        }
    }
}
