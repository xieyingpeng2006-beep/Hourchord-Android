package com.hourchord.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val AUDIO_JOURNAL_ROUTE = "audio-journal"
internal const val AUDIO_JOURNAL_OVERLAY_OPTION = "audio_journal.overlay"
internal const val AUDIO_JOURNAL_TAG_PREFIX = "audio:"
private const val AUDIO_JOURNAL_CHANNEL = "audio_journal"
private const val AUDIO_JOURNAL_NOTIF_ID = 4102
private const val AUDIO_JOURNAL_SAMPLE_RATE = 16_000
private const val AUDIO_JOURNAL_MAX_MS = 30L * 60L * 1000L

internal data class AudioJournalCompleted(
    val fileName: String,
    val durationMillis: Long,
    val startedAtMillis: Long,
)

internal object AudioJournalState {
    private val mutableRecording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = mutableRecording.asStateFlow()

    private val mutableStartedAt = MutableStateFlow(0L)
    val startedAt: StateFlow<Long> = mutableStartedAt.asStateFlow()

    private val mutableFileName = MutableStateFlow("")
    val fileName: StateFlow<String> = mutableFileName.asStateFlow()

    private val mutableLevel = MutableStateFlow(0f)
    val level: StateFlow<Float> = mutableLevel.asStateFlow()

    private val mutableError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = mutableError.asStateFlow()

    private val mutableCompleted = MutableSharedFlow<AudioJournalCompleted>(extraBufferCapacity = 4)
    val completed: SharedFlow<AudioJournalCompleted> = mutableCompleted.asSharedFlow()

    fun updateActive(active: Boolean, startedAt: Long = 0L, fileName: String = "") {
        mutableRecording.value = active
        mutableStartedAt.value = startedAt
        mutableFileName.value = fileName
        if (!active) mutableLevel.value = 0f
    }

    fun updateLevel(level: Float) {
        mutableLevel.value = level.coerceIn(0f, 1f)
    }

    fun postError(message: String?) {
        mutableError.value = message
    }

    fun emitCompleted(item: AudioJournalCompleted) {
        mutableCompleted.tryEmit(item)
    }
}

private val safeAudioFilePattern = Regex("^[A-Za-z0-9._-]+\\.wav$")

internal fun audioJournalDirectory(context: Context): File =
    File(context.applicationContext.filesDir, "audio_journal").apply { mkdirs() }

internal fun audioJournalFile(context: Context, tag: String): File? {
    if (!tag.startsWith(AUDIO_JOURNAL_TAG_PREFIX)) return null
    val name = tag.removePrefix(AUDIO_JOURNAL_TAG_PREFIX).trim()
    if (!safeAudioFilePattern.matches(name)) return null
    return File(audioJournalDirectory(context), name)
}

internal fun formatAudioDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return String.format(Locale.ROOT, "%02d:%02d", m, s)
}

internal suspend fun transcribeAudioJournalFile(
    context: Context,
    file: File,
    mode: VoiceLanguageMode,
): Result<String> = withContext(Dispatchers.IO) {
    if (!file.exists() || file.length() <= 44L) {
        return@withContext Result.failure(IllegalStateException("录音文件不存在或为空"))
    }
    val bytes = runCatching { file.readBytes() }.getOrElse {
        return@withContext Result.failure(IllegalStateException("读取录音文件失败"))
    }
    if (bytes.size <= 44) {
        return@withContext Result.failure(IllegalStateException("录音内容过短"))
    }
    val pcmLen = bytes.size - 44
    val sampleCount = pcmLen / 2
    if (sampleCount <= 0) {
        return@withContext Result.failure(IllegalStateException("没有有效的音频采样"))
    }
    val samples = FloatArray(sampleCount)
    val buf = ByteBuffer.wrap(bytes, 44, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until sampleCount) {
        samples[i] = (buf.short.toFloat() / 32768f).coerceIn(-1f, 1f)
    }
    LocalSenseVoiceEngine.decodeUtterance(context.applicationContext, samples, mode, AUDIO_JOURNAL_SAMPLE_RATE)
        .map { sanitizeRecognizedSpeech(it) }
}

class AudioJournalService : Service() {
    companion object {
        const val ACTION_START = "com.hourchord.android.audio_journal.START"
        const val ACTION_STOP = "com.hourchord.android.audio_journal.STOP"
        const val ACTION_REFRESH_OVERLAY = "com.hourchord.android.audio_journal.REFRESH_OVERLAY"

        fun startRecording(context: Context) {
            val intent = Intent(context, AudioJournalService::class.java).apply { action = ACTION_START }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopRecording(context: Context) {
            val intent = Intent(context, AudioJournalService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }

        fun refreshOverlay(context: Context) {
            if (!AudioJournalState.recording.value) return
            val intent = Intent(context, AudioJournalService::class.java).apply { action = ACTION_REFRESH_OVERLAY }
            runCatching { context.startService(intent) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recordingJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var startedAtMs: Long = 0L
    private var activeFile: File? = null
    private var overlayView: View? = null
    private var overlayTimerView: TextView? = null
    private var overlayLp: WindowManager.LayoutParams? = null
    private val overlayTicker = object : Runnable {
        override fun run() {
            if (AudioJournalState.recording.value && overlayTimerView != null) {
                val elapsed = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                overlayTimerView?.text = formatAudioDuration(elapsed)
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopRecordingAndFinish()
            ACTION_REFRESH_OVERLAY -> syncOverlayWithSettings()
            else -> startForegroundRecording()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundRecording() {
        val snap = runCatching { Store.get(applicationContext).state.value }.getOrNull()
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!micGranted || snap?.isAppPermissionLocallyDisabled(PERM_KEY_MICROPHONE) == true) {
            AudioJournalState.postError("麦克风权限未开启，无法开始录音。")
            stopSelf()
            return
        }
        if (recordingJob?.isActive == true) {
            syncOverlayWithSettings()
            return
        }

        val notification = buildRecordingNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                AUDIO_JOURNAL_NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(AUDIO_JOURNAL_NOTIF_ID, notification)
        }

        val now = System.currentTimeMillis()
        startedAtMs = now
        val stamp = Instant.ofEpochMilli(now)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT))
        val outFile = File(audioJournalDirectory(this), "$stamp.wav")
        activeFile = outFile
        AudioJournalState.postError(null)
        AudioJournalState.updateActive(active = true, startedAt = now, fileName = outFile.name)
        syncOverlayWithSettings()

        recordingJob = scope.launch(Dispatchers.IO) {
            recordPcmToWav(outFile, now)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun recordPcmToWav(outFile: File, startedAt: Long) {
        val minBuf = AudioRecord.getMinBufferSize(
            AUDIO_JOURNAL_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(3200)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                AUDIO_JOURNAL_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2,
            )
        }.getOrNull()
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder?.release() }
            withContext(Dispatchers.Main.immediate) {
                AudioJournalState.postError("无法打开麦克风录音设备，请检查权限或是否有其他应用占用。")
                cleanupAfterStop(saveResult = false)
            }
            return
        }
        audioRecord = recorder
        var totalDataBytes = 0L
        val recordOk = runCatching {
            recorder.startRecording()
            val pcmBuf = ShortArray(minBuf / 2)
            val byteBuf = ByteArray(pcmBuf.size * 2)
            BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                bos.write(ByteArray(44))
                while (scope.isActive && AudioJournalState.recording.value) {
                    if (System.currentTimeMillis() - startedAt >= AUDIO_JOURNAL_MAX_MS) {
                        break
                    }
                    val read = recorder.read(pcmBuf, 0, pcmBuf.size)
                    if (read > 0) {
                        var sumSq = 0.0
                        var outIdx = 0
                        for (i in 0 until read) {
                            val s = pcmBuf[i].toInt()
                            byteBuf[outIdx++] = (s and 0xFF).toByte()
                            byteBuf[outIdx++] = ((s ushr 8) and 0xFF).toByte()
                            val norm = s / 32768.0
                            sumSq += norm * norm
                        }
                        bos.write(byteBuf, 0, read * 2)
                        totalDataBytes += read * 2L
                        val rms = sqrt(sumSq / read).toFloat()
                        AudioJournalState.updateLevel((rms * 4.5f).coerceIn(0f, 1f))
                    } else if (read < 0) {
                        break
                    }
                }
                bos.flush()
            }
            true
        }.getOrElse {
            false
        }
        runCatching {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        }
        runCatching { recorder.release() }
        audioRecord = null

        if (recordOk && totalDataBytes > 0L) {
            runCatching { writeWavHeader(outFile, totalDataBytes, AUDIO_JOURNAL_SAMPLE_RATE, 1, 16) }
        }
        val dur = (System.currentTimeMillis() - startedAt).coerceAtLeast(1000L)
        withContext(Dispatchers.Main.immediate) {
            if (recordOk && totalDataBytes > 0L) {
                AudioJournalState.emitCompleted(
                    AudioJournalCompleted(
                        fileName = outFile.name,
                        durationMillis = dur,
                        startedAtMillis = startedAt,
                    ),
                )
            } else {
                runCatching { outFile.delete() }
                if (AudioJournalState.error.value == null) {
                    AudioJournalState.postError("录音已取消或未采集到有效音频。")
                }
            }
            cleanupAfterStop(saveResult = false)
        }
    }

    private fun writeWavHeader(
        file: File,
        totalAudioLen: Long,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
    ) {
        val totalDataLen = totalAudioLen + 36L
        val byteRate = sampleRate.toLong() * channels * bitsPerSample / 8L
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen.toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate.toInt())
            putShort((channels * bitsPerSample / 8).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(totalAudioLen.toInt())
        }.array()
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header)
        }
    }

    private fun stopRecordingAndFinish() {
        AudioJournalState.updateActive(active = false)
        if (recordingJob == null || recordingJob?.isActive != true) {
            cleanupAfterStop(saveResult = false)
        }
    }

    private fun cleanupAfterStop(saveResult: Boolean) {
        if (!saveResult) {
            AudioJournalState.updateActive(active = false)
        }
        removeOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun syncOverlayWithSettings() {
        val snap = runCatching { Store.get(applicationContext).state.value }.getOrNull()
        val wantOverlay = snap?.option(AUDIO_JOURNAL_OVERLAY_OPTION) == "on"
        val overlayEnabled = OverlayAccess.granted(this) &&
            snap?.isAppPermissionLocallyDisabled(PERM_KEY_OVERLAY_WINDOW) != true
        if (AudioJournalState.recording.value && wantOverlay && overlayEnabled) {
            showOverlay()
        } else {
            removeOverlay()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOverlay() {
        if (overlayView != null) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val density = resources.displayMetrics.density
        val padH = (12 * density).toInt()
        val padV = (8 * density).toInt()
        val dotSize = (8 * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 22f * density
                setColor(AndroidColor.argb(232, 24, 24, 28))
                setStroke((1 * density).toInt().coerceAtLeast(1), AndroidColor.argb(64, 255, 255, 255))
            }
            elevation = 8f * density
        }

        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AndroidColor.rgb(226, 62, 74))
            }
        }
        root.addView(dot, LinearLayout.LayoutParams(dotSize, dotSize).apply {
            rightMargin = (8 * density).toInt()
        })

        val timerText = TextView(this).apply {
            text = formatAudioDuration((System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L))
            setTextColor(AndroidColor.WHITE)
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
        }
        root.addView(timerText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            rightMargin = (12 * density).toInt()
        })
        overlayTimerView = timerText

        val stopBtn = TextView(this).apply {
            text = "停止"
            setTextColor(AndroidColor.WHITE)
            textSize = 12f
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(AndroidColor.rgb(184, 41, 64))
            }
            setOnClickListener { stopRecordingAndFinish() }
        }
        root.addView(stopBtn)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (24 * density).toInt()
            y = (120 * density).toInt()
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var touchDownX = 0f
        var touchDownY = 0f
        var dragged = false
        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    touchDownX = event.rawX
                    touchDownY = event.rawY
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchDownX).toInt()
                    val dy = (event.rawY - touchDownY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) dragged = true
                    lp.x = startX + dx
                    lp.y = startY + dy
                    runCatching { wm.updateViewLayout(root, lp) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        val open = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        runCatching { startActivity(open) }
                    }
                    true
                }
                else -> false
            }
        }

        val added = runCatching { wm.addView(root, lp) }.isSuccess
        if (added) {
            overlayView = root
            overlayLp = lp
            mainHandler.removeCallbacks(overlayTicker)
            mainHandler.post(overlayTicker)
        } else {
            overlayTimerView = null
        }
    }

    private fun removeOverlay() {
        mainHandler.removeCallbacks(overlayTicker)
        val view = overlayView ?: return
        overlayView = null
        overlayTimerView = null
        overlayLp = null
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    private fun buildRecordingNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(AUDIO_JOURNAL_CHANNEL, "录音笔记", NotificationManager.IMPORTANCE_LOW),
        )
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this, 4101, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, AudioJournalService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this, 4102, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, AUDIO_JOURNAL_CHANNEL)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle("正在录音笔记")
            .setContentText("录音保存于本机私有目录，点击可返回应用或停止")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPi)
            .addAction(Notification.Action.Builder(null, "停止录音", stopPi).build())
            .build()
    }

    override fun onDestroy() {
        AudioJournalState.updateActive(active = false)
        removeOverlay()
        runCatching {
            audioRecord?.let { rec ->
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop()
                rec.release()
            }
        }
        audioRecord = null
        scope.cancel()
        super.onDestroy()
    }
}
