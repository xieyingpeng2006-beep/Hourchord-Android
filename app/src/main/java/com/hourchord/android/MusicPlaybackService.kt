package com.hourchord.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val OPEN_MUSIC = "com.hourchord.android.OPEN_MUSIC"
const val MUSIC_ONLINE_FAVORITES_OPTION = "music.online_favorites"

private const val ACTION_PLAY_ENTRY = "com.hourchord.android.music.PLAY_ENTRY"
private const val ACTION_TOGGLE = "com.hourchord.android.music.TOGGLE"
private const val ACTION_NEXT = "com.hourchord.android.music.NEXT"
private const val ACTION_PREV = "com.hourchord.android.music.PREV"
private const val ACTION_SEEK = "com.hourchord.android.music.SEEK"
private const val ACTION_REPEAT = "com.hourchord.android.music.REPEAT"
private const val ACTION_TOGGLE_FAVORITE = "com.hourchord.android.music.TOGGLE_FAVORITE"
private const val ACTION_STOP = "com.hourchord.android.music.STOP"
private const val ACTION_CLEAR_QUEUE = "com.hourchord.android.music.CLEAR_QUEUE"
private const val ACTION_SYNC_QUEUE = "com.hourchord.android.music.SYNC_QUEUE"
private const val ACTION_RETRY_CURRENT = "com.hourchord.android.music.RETRY_CURRENT"

private const val EXTRA_ENTRY_ID = "entry_id"
private const val EXTRA_POSITION_MS = "position_ms"
private const val EXTRA_FOREGROUND = "foreground"

private const val MUSIC_CHANNEL = "music_playback"
private const val MUSIC_NOTIFICATION_ID = 7001

internal const val PLAYBACK_STARTUP_TIMEOUT_MS = 15_000L
internal const val PLAYBACK_STALL_TIMEOUT_MS = 8_000L
internal const val MAX_IN_PLACE_RECOVERY_ATTEMPTS = 2
internal const val MAX_AUTO_SKIP_GRAY_TRACKS = 3

/**
 * 播放稳定性状态机纯逻辑（提取为纯 Kotlin 便于 MusicPlaybackStabilityTest 覆盖）：
 * - 三层护栏：mediaGeneration / playbackAttempt / playIntent；
 * - 原位续播次数上限（2 次）与试听截断防护；
 * - 自动连播遇灰歌有界跳过上限（最多 3 首）。
 */
internal object MusicStabilityPolicy {
    fun shouldAttemptInPlaceRecovery(
        isOnline: Boolean,
        attemptCount: Int,
        errorCode: MusicErrorCode?,
    ): Boolean {
        if (!isOnline) return false
        if (attemptCount >= MAX_IN_PLACE_RECOVERY_ATTEMPTS) return false
        if (errorCode != null && errorCode.isRightsOrAuthDenied) return false
        return true
    }

    /** 检查续播拉回的新音频是否被静默降级为短于续播点的试听片段。 */
    fun isTruncatedPreviewAfterResume(savedPositionMs: Int, newDurationMs: Int): Boolean =
        savedPositionMs > 5_000 && newDurationMs > 0 && newDurationMs + 1_500 < savedPositionMs

    fun shouldAutoSkipAfterFailure(
        autoAdvance: Boolean,
        consecutiveSkips: Int,
        queueSize: Int,
    ): Boolean = autoAdvance && consecutiveSkips < MAX_AUTO_SKIP_GRAY_TRACKS && queueSize > 1
}

fun Snapshot.onlineFavoriteKeys(): Set<String> =
    parseOnlineFavoriteKeys(option(MUSIC_ONLINE_FAVORITES_OPTION))

internal fun parseOnlineFavoriteKeys(raw: String): Set<String> =
    raw.split('\n')
        .map(String::trim)
        .filter(String::isNotEmpty)
        .toSet()

object MusicPlayerController {
    internal val mutableState = MutableStateFlow(PlaybackStateSnapshot())
    val state: StateFlow<PlaybackStateSnapshot> = mutableState.asStateFlow()

    /** 启动并播放指定统一队列与目标条目（同时支持本地音频与三平台在线单曲）。 */
    fun playQueue(
        context: Context,
        items: List<PlayQueueItem>,
        targetQueueEntryId: String,
    ) {
        if (items.isEmpty()) return
        val chosen = items.firstOrNull { it.queueEntryId == targetQueueEntryId } ?: items.first()
        mutableState.update {
            it.copy(
                queueItems = items,
                queueIds = items.filter { q -> q.isLocal }.map { q -> q.trackId },
                currentQueueEntryId = chosen.queueEntryId,
            )
        }
        val intent = Intent(context, MusicPlaybackService::class.java).apply {
            action = ACTION_PLAY_ENTRY
            putExtra(EXTRA_ENTRY_ID, chosen.queueEntryId)
            putExtra(EXTRA_FOREGROUND, true)
        }
        startForegroundSafe(context, intent)
    }

    /** 兼容既有本地曲库点播接口。 */
    fun playTrack(context: Context, trackId: String, queueIds: List<String>, tracksById: Map<String, Entry> = emptyMap()) {
        val ids = queueIds.ifEmpty { listOf(trackId) }.distinct()
        val items = ids.map { id ->
            tracksById[id]?.let { PlayQueueItem.fromLocalEntry(it) } ?: PlayQueueItem(
                queueEntryId = id,
                source = MusicTrackSource.LOCAL,
                trackId = id,
                title = "本地音频",
            )
        }
        playQueue(context, items, trackId)
    }

    /** 在播放队列中点击指定条目切换播放（保留当前队列顺序与一次性插歌）。 */
    fun playQueueEntry(context: Context, queueEntryId: String) {
        val current = mutableState.value
        if (current.queueItems.none { it.queueEntryId == queueEntryId }) return
        val intent = Intent(context, MusicPlaybackService::class.java).apply {
            action = ACTION_PLAY_ENTRY
            putExtra(EXTRA_ENTRY_ID, queueEntryId)
            putExtra(EXTRA_FOREGROUND, true)
        }
        startForegroundSafe(context, intent)
    }

    fun togglePlayPause(context: Context) {
        val snapshot = mutableState.value
        if (snapshot.trackId.isEmpty() && snapshot.queueItems.isEmpty()) return
        val asForeground = !snapshot.isPlaying
        val intent = Intent(context, MusicPlaybackService::class.java).apply {
            action = ACTION_TOGGLE
            putExtra(EXTRA_FOREGROUND, asForeground)
        }
        if (asForeground) startForegroundSafe(context, intent) else runCatching { context.startService(intent) }
    }

    fun retryCurrent(context: Context) {
        if (mutableState.value.currentQueueEntryId.isEmpty() && mutableState.value.trackId.isEmpty()) return
        val intent = Intent(context, MusicPlaybackService::class.java).apply {
            action = ACTION_RETRY_CURRENT
            putExtra(EXTRA_FOREGROUND, true)
        }
        startForegroundSafe(context, intent)
    }

    fun next(context: Context) {
        if (mutableState.value.trackId.isEmpty() && mutableState.value.queueItems.isEmpty()) return
        val intent = Intent(context, MusicPlaybackService::class.java).apply {
            action = ACTION_NEXT
            putExtra(EXTRA_FOREGROUND, true)
        }
        startForegroundSafe(context, intent)
    }

    fun prev(context: Context) {
        if (mutableState.value.trackId.isEmpty() && mutableState.value.queueItems.isEmpty()) return
        val intent = Intent(context, MusicPlaybackService::class.java).apply {
            action = ACTION_PREV
            putExtra(EXTRA_FOREGROUND, true)
        }
        startForegroundSafe(context, intent)
    }

    fun seekTo(context: Context, positionMs: Int, queueEntryId: String) {
        val current = mutableState.value
        if (queueEntryId.isEmpty() || current.currentQueueEntryId != queueEntryId ||
            current.isPreparing || current.error != null
        ) return
        val clamped = positionMs.coerceIn(0, current.durationMs.coerceAtLeast(0))
        mutableState.update { it.copy(positionMs = clamped) }
        val intent = Intent(context, MusicPlaybackService::class.java).apply {
            action = ACTION_SEEK
            putExtra(EXTRA_ENTRY_ID, queueEntryId)
            putExtra(EXTRA_POSITION_MS, clamped)
        }
        runCatching { context.startService(intent) }
    }

    fun cycleRepeatMode(context: Context): MusicRepeatMode {
        val modes = MusicRepeatMode.entries
        val current = mutableState.value.repeatMode
        val next = modes[(modes.indexOf(current) + 1) % modes.size]
        mutableState.update { it.copy(repeatMode = next) }
        if (mutableState.value.trackId.isNotEmpty()) {
            val intent = Intent(context, MusicPlaybackService::class.java).setAction(ACTION_REPEAT)
            runCatching { context.startService(intent) }
        }
        return next
    }

    fun stop(context: Context) {
        mutableState.update {
            PlaybackStateSnapshot(
                repeatMode = it.repeatMode,
                queueIds = it.queueIds,
                queueItems = it.queueItems,
            )
        }
        val intent = Intent(context, MusicPlaybackService::class.java).setAction(ACTION_STOP)
        runCatching { context.startService(intent) }
    }

    /** 一次性插歌播放（插入当前曲目紧邻下一首，打上插播标签，播完/切走自动出队）。 */
    fun insertOneShotNext(context: Context, items: List<PlayQueueItem>) {
        if (items.isEmpty()) return
        val current = mutableState.value
        if (current.trackId.isEmpty() && current.queueItems.isEmpty()) {
            val first = items.first().copy(oneShot = false)
            val rest = items.drop(1).map { it.copy(oneShot = true) }
            playQueue(context, listOf(first) + rest, first.queueEntryId)
            return
        }
        val nextQueue = insertOneShotNextInQueue(current.queueItems, current.currentQueueEntryId, items)
        mutableState.update {
            it.copy(
                queueItems = nextQueue,
                queueIds = nextQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
            )
        }
        pushQueueSync(context)
    }

    /** 将已有队列条目移到紧邻下一首（常驻位置调整）。 */
    fun moveQueueEntryNext(context: Context, queueEntryId: String) {
        val current = mutableState.value
        val nextQueue = moveQueueItemNext(current.queueItems, current.currentQueueEntryId, queueEntryId)
        if (nextQueue == current.queueItems) return
        mutableState.update {
            it.copy(
                queueItems = nextQueue,
                queueIds = nextQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
            )
        }
        pushQueueSync(context)
    }

    /** 在播放队列内拖动排序（不中断正在播放曲目）。 */
    fun reorderQueue(context: Context, fromIndex: Int, toIndex: Int) {
        val current = mutableState.value
        val nextQueue = reorderListItem(current.queueItems, fromIndex, toIndex)
        if (nextQueue == current.queueItems) return
        mutableState.update {
            it.copy(
                queueItems = nextQueue,
                queueIds = nextQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
            )
        }
        pushQueueSync(context)
    }

    /** 将指定曲目插入下一首（非一次性，常驻保留）。 */
    fun insertNextItem(context: Context, item: PlayQueueItem) {
        val current = mutableState.value
        if (current.trackId.isEmpty() && current.queueItems.isEmpty()) {
            playQueue(context, listOf(item), item.queueEntryId)
            return
        }
        val filtered = current.queueItems.filterNot { !it.oneShot && it.compositeKey == item.compositeKey }.toMutableList()
        val curIdx = filtered.indexOfFirst { it.queueEntryId == current.currentQueueEntryId }
        if (curIdx >= 0) filtered.add(curIdx + 1, item.copy(oneShot = false)) else filtered.add(0, item.copy(oneShot = false))
        mutableState.update {
            it.copy(
                queueItems = filtered,
                queueIds = filtered.filter { q -> q.isLocal }.map { q -> q.trackId },
            )
        }
        pushQueueSync(context)
    }

    /** 向队尾追加去重后的曲目列表。 */
    fun appendItemsToQueue(context: Context, items: List<PlayQueueItem>) {
        if (items.isEmpty()) return
        val current = mutableState.value
        val existingKeys = current.queueItems.mapTo(hashSetOf()) { it.compositeKey }
        val toAdd = items.filter { it.compositeKey !in existingKeys }.distinctBy { it.compositeKey }
        if (toAdd.isEmpty()) return
        val nextQueue = current.queueItems + toAdd
        mutableState.update {
            it.copy(
                queueItems = nextQueue,
                queueIds = nextQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
            )
        }
        if (current.trackId.isNotEmpty()) pushQueueSync(context)
    }

    /** 从队列移除指定条目；若移除的是正在播放的曲目则自动切至下一首或停止。 */
    fun removeQueueEntry(context: Context, queueEntryId: String) {
        val current = mutableState.value
        val idx = current.queueItems.indexOfFirst { it.queueEntryId == queueEntryId }
        if (idx < 0) return
        val nextQueue = current.queueItems.filterIndexed { i, _ -> i != idx }
        if (queueEntryId == current.currentQueueEntryId) {
            if (nextQueue.isNotEmpty()) {
                val target = nextQueue[idx.coerceAtMost(nextQueue.lastIndex)]
                playQueue(context, nextQueue, target.queueEntryId)
            } else {
                mutableState.update { PlaybackStateSnapshot(repeatMode = it.repeatMode) }
                stop(context)
            }
            return
        }
        mutableState.update {
            it.copy(
                queueItems = nextQueue,
                queueIds = nextQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
            )
        }
        if (current.trackId.isNotEmpty()) pushQueueSync(context)
    }

    fun clearQueue(context: Context) {
        val app = context.applicationContext
        mutableState.update { PlaybackStateSnapshot(repeatMode = it.repeatMode) }
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                Store.get(app).write { delete("options", "key = ?", arrayOf(MUSIC_LAST_SESSION_OPTION)) }
            }
        }
        val intent = Intent(app, MusicPlaybackService::class.java).setAction(ACTION_CLEAR_QUEUE)
        runCatching { app.startService(intent) }
    }

    /** 应用冷启动时从上次持久化会话恢复队列与当前曲目卡片（静默不自动出声）。 */
    fun restoreSessionIfIdle(session: MusicPlaybackSession?, tracksById: Map<String, Entry>, onlineFavs: Set<String>) {
        if (session == null) return
        val current = mutableState.value
        if (current.trackId.isNotEmpty() || current.queueItems.isNotEmpty()) return
        val validItems = session.queueItems.mapNotNull { item ->
            if (item.isLocal) {
                tracksById[item.trackId]?.let { entry ->
                    PlayQueueItem.fromLocalEntry(entry, oneShot = item.oneShot, queueEntryId = item.queueEntryId)
                }
            } else item
        }
        if (validItems.isEmpty()) return
        val active = validItems.firstOrNull { it.queueEntryId == session.currentQueueEntryId } ?: validItems.first()
        val fav = if (active.isLocal) tracksById[active.trackId]?.flag == true else active.compositeKey in onlineFavs
        mutableState.update {
            PlaybackStateSnapshot(
                trackId = active.trackId,
                source = active.source,
                currentQueueEntryId = active.queueEntryId,
                title = active.title,
                artist = active.artist,
                album = active.album,
                coverFile = active.coverFile,
                coverUrl = active.coverUrl,
                coverFallbackUrls = active.coverFallbackUrls,
                accentArgb = active.accentArgb,
                secondaryAccentArgb = active.secondaryAccentArgb,
                isFavorite = fav,
                durationMs = active.durationMs.toInt().coerceAtLeast(0),
                repeatMode = session.repeatMode,
                queueItems = validItems,
                queueIds = validItems.filter { q -> q.isLocal }.map { q -> q.trackId },
            )
        }
    }

    /** 曲库或收藏变动时同步队列元数据、收藏态与通知栏图标。 */
    fun syncQueue(context: Context, tracks: List<Entry>, onlineFavorites: Set<String> = emptySet()) {
        val byId = tracks.associateBy { it.id }
        val current = mutableState.value
        val refreshedQueue = current.queueItems.mapNotNull { item ->
            if (item.isLocal) {
                byId[item.trackId]?.let { entry ->
                    PlayQueueItem.fromLocalEntry(entry, oneShot = item.oneShot, queueEntryId = item.queueEntryId)
                }
            } else item
        }
        if (current.trackId.isEmpty()) {
            val nextIds = refreshedQueue.filter { it.isLocal }.map { it.trackId }
            if (refreshedQueue != current.queueItems) {
                mutableState.update { it.copy(queueItems = refreshedQueue, queueIds = nextIds) }
            }
            return
        }
        if (current.source == MusicTrackSource.LOCAL && current.trackId !in byId) {
            stop(context)
            mutableState.update {
                PlaybackStateSnapshot(
                    repeatMode = it.repeatMode,
                    queueItems = refreshedQueue,
                    queueIds = refreshedQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
                )
            }
            return
        }
        val activeEntry = if (current.source == MusicTrackSource.LOCAL) byId[current.trackId] else null
        val meta = activeEntry?.trackMeta()
        val nextTitle = activeEntry?.title ?: current.title
        val nextArtist = activeEntry?.tag?.ifBlank { "本地音频" } ?: current.artist
        val nextAlbum = meta?.album ?: current.album
        val nextCover = meta?.coverFile ?: current.coverFile
        val nextAccent = meta?.accentArgb ?: current.accentArgb
        val nextAccent2 = meta?.secondaryAccentArgb ?: current.secondaryAccentArgb
        val nextFav = if (current.source == MusicTrackSource.LOCAL) {
            activeEntry?.flag == true
        } else {
            current.compositeTrackKey in onlineFavorites
        }
        val changed = refreshedQueue != current.queueItems ||
            nextTitle != current.title ||
            nextArtist != current.artist ||
            nextAlbum != current.album ||
            nextCover != current.coverFile ||
            nextAccent != current.accentArgb ||
            nextAccent2 != current.secondaryAccentArgb ||
            nextFav != current.isFavorite
        if (!changed) return
        mutableState.update {
            it.copy(
                title = nextTitle,
                artist = nextArtist,
                album = nextAlbum,
                coverFile = nextCover,
                accentArgb = nextAccent,
                secondaryAccentArgb = nextAccent2,
                isFavorite = nextFav,
                queueItems = refreshedQueue,
                queueIds = refreshedQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
            )
        }
        if (current.isPlaying || current.isPreparing) {
            pushQueueSync(context)
        }
    }

    private fun pushQueueSync(context: Context) {
        val intent = Intent(context, MusicPlaybackService::class.java).setAction(ACTION_SYNC_QUEUE)
        runCatching { context.startService(intent) }
    }

    private fun startForegroundSafe(context: Context, intent: Intent) {
        runCatching { context.startForegroundService(intent) }
    }
}

@OptIn(UnstableApi::class)
class MusicPlaybackService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: Store
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var mediaSession: MediaSession
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var exoPlayer: ExoPlayer? = null
    private var activePlayerListener: Player.Listener? = null
    private val decryptedCookieCache = java.util.concurrent.ConcurrentHashMap<MusicPlatform, Pair<String, String>>()
    private var progressJob: Job? = null
    private var loadJob: Job? = null
    private var coverJob: Job? = null
    private var lyricJob: Job? = null
    private var watchdogJob: Job? = null

    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    // 三层竞态护栏 + 续播与跳过计数器
    private var mediaGeneration = 0L
    private var countedPlayGeneration = -1L
    private var playbackAttempt = 0L
    private var playIntent = false
    private var pausedByTransientFocus = false
    private var inForeground = false
    private var recoveryAttempts = 0
    private var pendingRecoveryPositionMs = 0
    private var consecutiveAutoSkips = 0
    private var waitingForNetworkRecovery = false
    private var currentActiveItem: PlayQueueItem? = null

    private var currentCoverBitmap: Bitmap? = null
    private var currentCoverKey: String = ""

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                pausedByTransientFocus = false
                pausePlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                if (playIntent || MusicPlayerController.mutableState.value.isPlaying) {
                    pausedByTransientFocus = true
                    pausePlayback()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                runCatching { exoPlayer?.volume = 0.25f }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                runCatching { exoPlayer?.volume = 1.0f }
                if (pausedByTransientFocus) {
                    pausedByTransientFocus = false
                    resumeOrReplay()
                }
            }
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pausedByTransientFocus = false
                pausePlayback()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = Store.get(applicationContext)
        audioManager = getSystemService(AudioManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        ensureNotificationChannel()

        mediaSession = MediaSession(this, "HourchordMusic").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { resumeOrReplay() }
                override fun onPause() {
                    pausedByTransientFocus = false
                    pausePlayback()
                }
                override fun onSkipToNext() { skip(forward = true, userTriggered = true) }
                override fun onSkipToPrevious() { skip(forward = false, userTriggered = true) }
                override fun onSeekTo(pos: Long) { seekPlayback(pos.toInt()) }
                override fun onStop() { stopAndRelease() }
                override fun onCustomAction(action: String, extras: Bundle?) {
                    when (action) {
                        ACTION_TOGGLE_FAVORITE -> toggleFavoriteCurrent()
                        ACTION_STOP -> stopAndRelease()
                    }
                }
            })
            isActive = true
        }

        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(noisyReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(noisyReceiver, filter)
        }
        registerNetworkRecoveryCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requiresForeground = intent?.getBooleanExtra(EXTRA_FOREGROUND, false) == true
        if (requiresForeground && !inForeground) {
            promoteToForeground()
        }
        when (intent?.action) {
            ACTION_PLAY_ENTRY -> {
                val entryId = intent.getStringExtra(EXTRA_ENTRY_ID).orEmpty()
                val item = MusicPlayerController.mutableState.value.queueItems
                    .firstOrNull { it.queueEntryId == entryId }
                    ?: MusicPlayerController.mutableState.value.queueItems.firstOrNull()
                if (item != null) {
                    consecutiveAutoSkips = 0
                    playQueueItem(item, autoAdvance = false, resumePositionMs = 0)
                } else if (requiresForeground) {
                    stopAndRelease()
                }
            }
            ACTION_TOGGLE -> {
                if (playIntent || MusicPlayerController.mutableState.value.isPlaying) {
                    pausedByTransientFocus = false
                    pausePlayback()
                } else {
                    resumeOrReplay()
                }
            }
            ACTION_RETRY_CURRENT -> {
                val cur = currentActiveItem
                    ?: MusicPlayerController.mutableState.value.let { st ->
                        st.queueItems.firstOrNull { it.queueEntryId == st.currentQueueEntryId }
                    }
                if (cur != null) {
                    consecutiveAutoSkips = 0
                    recoveryAttempts = 0
                    playQueueItem(cur, autoAdvance = false, resumePositionMs = MusicPlayerController.mutableState.value.positionMs)
                }
            }
            ACTION_NEXT -> {
                consecutiveAutoSkips = 0
                skip(forward = true, userTriggered = true)
            }
            ACTION_PREV -> {
                consecutiveAutoSkips = 0
                skip(forward = false, userTriggered = true)
            }
            ACTION_SEEK -> {
                val queueEntryId = intent.getStringExtra(EXTRA_ENTRY_ID)
                if (queueEntryId == MusicPlayerController.mutableState.value.currentQueueEntryId) {
                    seekPlayback(intent.getIntExtra(EXTRA_POSITION_MS, 0))
                }
            }
            ACTION_REPEAT -> {
                persistPlaybackSessionAsync()
                updateNotificationAndSession()
            }
            ACTION_TOGGLE_FAVORITE -> toggleFavoriteCurrent()
            ACTION_SYNC_QUEUE -> {
                persistPlaybackSessionAsync()
                val st = MusicPlayerController.mutableState.value
                if (st.trackId.isNotEmpty()) {
                    loadCoverAsync(st.coverFile, st.coverUrl, st.coverFallbackUrls, mediaGeneration)
                    updateMediaMetadata(st.title, st.artist, st.album, st.durationMs.toLong(), currentCoverBitmap)
                }
                updateNotificationAndSession()
            }
            ACTION_STOP -> stopAndRelease()
            ACTION_CLEAR_QUEUE -> {
                persistPlaybackSessionAsync()
                stopAndRelease()
            }
            else -> if (requiresForeground && MusicPlayerController.mutableState.value.trackId.isEmpty()) stopAndRelease()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!MusicPlayerController.mutableState.value.isPlaying) {
            stopAndRelease()
        }
    }

    override fun onDestroy() {
        inForeground = false
        unregisterNetworkRecoveryCallback()
        cancelPlaybackCoroutines()
        releaseExoPlayer()
        releaseLocks()
        abandonAudioFocus()
        runCatching { unregisterReceiver(noisyReceiver) }
        mediaSession.isActive = false
        mediaSession.release()
        MusicPlayerController.mutableState.update {
            if (it.isPlaying || it.isPreparing || it.isRecovering) {
                it.copy(isPlaying = false, isPreparing = false, isRecovering = false, recoveryNotice = null)
            } else it
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cancelPlaybackCoroutines() {
        loadJob?.cancel()
        progressJob?.cancel()
        watchdogJob?.cancel()
        coverJob?.cancel()
        lyricJob?.cancel()
    }

    private fun playQueueItem(
        item: PlayQueueItem,
        autoAdvance: Boolean,
        resumePositionMs: Int = 0,
        isRecoveryAttempt: Boolean = false,
    ) {
        val gen = ++mediaGeneration
        val attempt = ++playbackAttempt
        loadJob?.cancel()
        releaseExoPlayer()
        watchdogJob?.cancel()
        progressJob?.cancel()
        if (!isRecoveryAttempt) {
            coverJob?.cancel()
            lyricJob?.cancel()
            recoveryAttempts = 0
            pendingRecoveryPositionMs = 0
        }
        waitingForNetworkRecovery = false
        currentActiveItem = item
        playIntent = true
        pausedByTransientFocus = false

        loadJob = serviceScope.launch {
            val snap = withContext(Dispatchers.IO) {
                store.state.value ?: run {
                    store.load()
                    store.state.value
                }
            }
            if (gen != mediaGeneration) return@launch

            val localEntry = if (item.isLocal) {
                snap?.get(Kind.TRACK)?.firstOrNull { it.id == item.trackId }
            } else null
            if (item.isLocal && localEntry == null) {
                handlePlaybackFailure(
                    item = item,
                    gen = gen,
                    errorCode = MusicErrorCode.UNAVAILABLE,
                    message = "本地曲目不存在或已被移除",
                    autoAdvance = autoAdvance,
                )
                return@launch
            }

            val resolvedItem = localEntry?.let {
                PlayQueueItem.fromLocalEntry(it, oneShot = item.oneShot, queueEntryId = item.queueEntryId)
            } ?: item
            currentActiveItem = resolvedItem

            val fav = if (resolvedItem.isLocal) {
                localEntry?.flag == true
            } else {
                resolvedItem.compositeKey in (snap?.onlineFavoriteKeys().orEmpty())
            }

            val existingQueue = MusicPlayerController.mutableState.value.queueItems
            val finalQueue = if (existingQueue.any { it.queueEntryId == resolvedItem.queueEntryId }) {
                existingQueue.map { if (it.queueEntryId == resolvedItem.queueEntryId) resolvedItem else it }
            } else {
                listOf(resolvedItem) + existingQueue
            }

            MusicPlayerController.mutableState.update { st ->
                st.copy(
                    trackId = resolvedItem.trackId,
                    source = resolvedItem.source,
                    currentQueueEntryId = resolvedItem.queueEntryId,
                    title = resolvedItem.title,
                    artist = resolvedItem.artist.ifBlank { if (resolvedItem.isLocal) "本地音频" else resolvedItem.source.label },
                    album = resolvedItem.album,
                    coverFile = resolvedItem.coverFile,
                    coverUrl = resolvedItem.coverUrl,
                    coverFallbackUrls = resolvedItem.coverFallbackUrls,
                    accentArgb = if (resolvedItem.accentArgb != 0L) resolvedItem.accentArgb else st.accentArgb.takeIf { isRecoveryAttempt } ?: 0L,
                    secondaryAccentArgb = if (resolvedItem.secondaryAccentArgb != 0L) resolvedItem.secondaryAccentArgb else st.secondaryAccentArgb.takeIf { isRecoveryAttempt } ?: 0L,
                    isFavorite = fav,
                    isPlaying = false,
                    isPreparing = !isRecoveryAttempt,
                    isRecovering = isRecoveryAttempt,
                    recoveryNotice = if (isRecoveryAttempt) "连接波动，正在无缝续播（$recoveryAttempts/$MAX_IN_PLACE_RECOVERY_ATTEMPTS）…" else null,
                    positionMs = if (resumePositionMs > 0) resumePositionMs else 0,
                    bufferedPositionMs = 0,
                    durationMs = resolvedItem.durationMs.toInt().coerceAtLeast(0),
                    queueItems = finalQueue,
                    queueIds = finalQueue.filter { it.isLocal }.map { it.trackId },
                    onlineLyrics = if (isRecoveryAttempt) st.onlineLyrics else "",
                    error = null,
                )
            }

            if (playIntent) acquireLocks()
            promoteToForeground()
            persistPlaybackSessionAsync()
            updateMediaMetadata(resolvedItem.title, resolvedItem.artist, resolvedItem.album, resolvedItem.durationMs, currentCoverBitmap)
            updateMediaPlaybackState(PlaybackState.STATE_BUFFERING, resumePositionMs.toLong())

            if (!isRecoveryAttempt) {
                loadCoverAsync(resolvedItem.coverFile, resolvedItem.coverUrl, resolvedItem.coverFallbackUrls, gen)
                if (!resolvedItem.isLocal) {
                    loadOnlineLyricsAsync(resolvedItem, gen)
                }
            }

            if (playIntent && !requestAudioFocus()) {
                handlePlaybackFailure(resolvedItem, gen, MusicErrorCode.UNAVAILABLE, "未能获取音频焦点，请稍后重试", autoAdvance = false)
                return@launch
            }

            try {
                if (resolvedItem.isLocal) {
                    val uri = checkNotNull(localEntry).body.toUri()
                    if (uri.scheme !in setOf("content", "file") && !(uri.scheme == null && uri.path?.startsWith("/") == true)) {
                        throw MusicApiException(MusicErrorCode.PERMISSION_DENIED, "请从本机重新选择这首歌曲的音频文件")
                    }
                    startExoPlayerLocal(resolvedItem, uri, gen, attempt, resumePositionMs, autoAdvance)
                } else {
                    val platform = checkNotNull(resolvedItem.source.toPlatformOrNull())
                    val account = store.state.value?.musicAccount(platform) ?: MusicAccountRecord(platform)
                    val streamUrl = OnlineMusicRepository.resolvePlayUrl(
                        store = store,
                        platform = platform,
                        trackId = resolvedItem.trackId,
                        account = account,
                        forceRefresh = isRecoveryAttempt,
                    )
                    if (gen != mediaGeneration || attempt != playbackAttempt) return@launch
                    if (store.state.value?.musicAccount(platform)?.revision.orEmpty() != account.revision) {
                        throw MusicApiException(MusicErrorCode.CANCELLED, "音乐账号已切换，请重新点播")
                    }
                    startExoPlayerOnline(resolvedItem, account, streamUrl, gen, attempt, resumePositionMs, autoAdvance)
                }
            } catch (err: MusicApiException) {
                if (gen != mediaGeneration) return@launch
                handlePlaybackFailure(resolvedItem, gen, err.code, err.userMessage, autoAdvance)
            } catch (err: kotlinx.coroutines.CancellationException) {
                throw err
            } catch (err: Throwable) {
                if (gen != mediaGeneration) return@launch
                handlePlaybackFailure(
                    item = resolvedItem,
                    gen = gen,
                    errorCode = MusicErrorCode.SERVICE_ERROR,
                    message = err.message ?: "无法播放该音频，请检查网络或文件权限",
                    autoAdvance = autoAdvance,
                )
            }
        }
    }

    private fun createExoPlayer(): ExoPlayer {
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val renderers = object : DefaultRenderersFactory(applicationContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(TeeAudioProcessor(MusicAudioFrame.Analyzer())))
                .build()
        }
        return ExoPlayer.Builder(applicationContext, renderers)
            .setAudioAttributes(attrs, false) // 我们自行精细管理 AudioFocus 与瞬态压低音量
            .setHandleAudioBecomingNoisy(false)
            .build()
            .also { exoPlayer = it }
    }

    private fun startExoPlayerLocal(
        item: PlayQueueItem,
        uri: android.net.Uri,
        gen: Long,
        attempt: Long,
        resumePositionMs: Int,
        autoAdvance: Boolean,
    ) {
        val player = createExoPlayer()
        attachExoPlayerListener(player, item, gen, attempt, resumePositionMs, autoAdvance)
        val source = ProgressiveMediaSource.Factory(MusicStreamCacheHolder.localDataSourceFactory(this))
            .createMediaSource(MediaItem.fromUri(uri))
        player.setMediaSource(source)
        if (resumePositionMs > 0) player.seekTo(resumePositionMs.toLong())
        player.playWhenReady = playIntent
        player.prepare()
        startWatchdog(item, gen, isStartup = true, autoAdvance = autoAdvance)
    }

    private fun startExoPlayerOnline(
        item: PlayQueueItem,
        account: MusicAccountRecord,
        streamUrl: String,
        gen: Long,
        attempt: Long,
        resumePositionMs: Int,
        autoAdvance: Boolean,
    ) {
        val platform = account.platform
        val player = createExoPlayer()
        attachExoPlayerListener(player, item, gen, attempt, resumePositionMs, autoAdvance)
        val dataSourceFactory = MusicStreamCacheHolder.onlineDataSourceFactory(this, platform) {
            val rec = store.state.value?.musicAccount(platform)
            if (rec?.revision == account.revision) MusicAccountVault.decryptCookie(rec) else ""
        }
        val mediaItem = MediaItem.Builder()
            .setUri(streamUrl)
            .setCustomCacheKey(MusicCdnPolicy.cacheKeyFor(platform, item.trackId, account.revision))
            .build()
        val source = ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
        player.setMediaSource(source)
        if (resumePositionMs > 0) player.seekTo(resumePositionMs.toLong())
        player.playWhenReady = playIntent
        player.prepare()
        startWatchdog(item, gen, isStartup = true, autoAdvance = autoAdvance)
    }

    private fun attachExoPlayerListener(
        player: ExoPlayer,
        item: PlayQueueItem,
        gen: Long,
        attempt: Long,
        resumePositionMs: Int,
        autoAdvance: Boolean,
    ) {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (gen != mediaGeneration || exoPlayer !== player) return
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        if (playIntent) {
                            startWatchdog(item, gen, isStartup = false, autoAdvance = autoAdvance)
                        }
                    }
                    Player.STATE_READY -> {
                        watchdogJob?.cancel()
                        val rawDur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }?.toInt()
                            ?: item.durationMs.toInt().coerceAtLeast(0)
                        if (resumePositionMs > 0 && MusicStabilityPolicy.isTruncatedPreviewAfterResume(resumePositionMs, rawDur)) {
                            // 拒绝静默回 0 秒：疑似掉线被降级为试听
                            playIntent = false
                            player.pause()
                            releaseLocks()
                            MusicPlayerController.mutableState.update {
                                it.copy(
                                    isPlaying = false,
                                    isPreparing = false,
                                    isRecovering = false,
                                    recoveryNotice = null,
                                    error = "当前音频短于续播位置（可能已被降级为试听片段），请检查登录状态或前往官方客户端确认完整权限。",
                                )
                            }
                            updateNotificationAndSession()
                            return
                        }
                        consecutiveAutoSkips = 0
                        val actuallyPlaying = playIntent && hasAudioFocus && player.playWhenReady
                        if (actuallyPlaying && !player.isPlaying) player.play()
                        MusicPlayerController.mutableState.update {
                            it.copy(
                                isPlaying = actuallyPlaying,
                                isPreparing = false,
                                isRecovering = false,
                                recoveryNotice = null,
                                durationMs = rawDur,
                                positionMs = player.currentPosition.toInt().coerceAtLeast(0),
                                bufferedPositionMs = player.bufferedPosition.toInt().coerceAtLeast(0),
                                error = null,
                            )
                        }
                        updateMediaMetadata(item.title, item.artist, item.album, rawDur.toLong(), currentCoverBitmap)
                        if (actuallyPlaying) {
                            acquireLocks()
                            promoteToForeground()
                            startProgressLoop(gen)
                            val shouldCount = gen != countedPlayGeneration && recoveryAttempts == 0
                            if (shouldCount) countedPlayGeneration = gen
                            recordTrackPlayed(item, rawDur, incrementCount = shouldCount)
                        } else {
                            releaseLocks()
                        }
                        updateNotificationAndSession()
                    }
                    Player.STATE_ENDED -> {
                        watchdogJob?.cancel()
                        progressJob?.cancel()
                        val st = MusicPlayerController.mutableState.value
                        val advanced = advanceQueueItem(
                            queue = st.queueItems,
                            currentQueueEntryId = st.currentQueueEntryId,
                            mode = st.repeatMode,
                            forward = true,
                            userTriggered = false,
                        )
                        if (advanced.nextQueue != st.queueItems) {
                            MusicPlayerController.mutableState.update {
                                it.copy(
                                    queueItems = advanced.nextQueue,
                                    queueIds = advanced.nextQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
                                )
                            }
                        }
                        if (advanced.nextItem != null) {
                            playQueueItem(advanced.nextItem, autoAdvance = true, resumePositionMs = 0)
                        } else {
                            playIntent = false
                            releaseLocks()
                            MusicPlayerController.mutableState.update {
                                it.copy(isPlaying = false, positionMs = it.durationMs)
                            }
                            updateNotificationAndSession()
                        }
                    }
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (gen != mediaGeneration || attempt != playbackAttempt || exoPlayer !== player) return
                watchdogJob?.cancel()
                val pos = runCatching { player.currentPosition.toInt().coerceAtLeast(0) }
                    .getOrDefault(MusicPlayerController.mutableState.value.positionMs)
                if (playIntent && !item.isLocal && MusicStabilityPolicy.shouldAttemptInPlaceRecovery(true, recoveryAttempts, null)) {
                    attemptInPlaceRecovery(item, gen, pos, autoAdvance)
                } else {
                    val msg = if (item.isLocal) {
                        "无法播放该本地音频：文件可能已被移动或读取权限已撤销。可重新选取文件或移除此曲目。"
                    } else {
                        "音频流播放失败（${error.errorCodeName}），可重试或切换下一首。"
                    }
                    handlePlaybackFailure(item, gen, MusicErrorCode.NETWORK_ERROR, msg, autoAdvance)
                }
            }
        })
    }

    private fun startWatchdog(item: PlayQueueItem, gen: Long, isStartup: Boolean, autoAdvance: Boolean) {
        watchdogJob?.cancel()
        if (item.isLocal) return
        val timeout = if (isStartup) PLAYBACK_STARTUP_TIMEOUT_MS else PLAYBACK_STALL_TIMEOUT_MS
        watchdogJob = serviceScope.launch {
            delay(timeout)
            if (gen != mediaGeneration || !playIntent) return@launch
            val p = exoPlayer ?: return@launch
            if (p.playbackState == Player.STATE_BUFFERING || (isStartup && p.playbackState != Player.STATE_READY)) {
                val pos = runCatching { p.currentPosition.toInt().coerceAtLeast(0) }
                    .getOrDefault(MusicPlayerController.mutableState.value.positionMs)
                if (MusicStabilityPolicy.shouldAttemptInPlaceRecovery(true, recoveryAttempts, MusicErrorCode.NETWORK_TIMEOUT)) {
                    attemptInPlaceRecovery(item, gen, pos, autoAdvance)
                } else {
                    handlePlaybackFailure(item, gen, MusicErrorCode.NETWORK_TIMEOUT, "音频缓冲超时，请检查网络或重试。", autoAdvance)
                }
            }
        }
    }

    private fun attemptInPlaceRecovery(item: PlayQueueItem, gen: Long, savedPositionMs: Int, autoAdvance: Boolean) {
        if (gen != mediaGeneration) return
        recoveryAttempts++
        pendingRecoveryPositionMs = savedPositionMs
        item.source.toPlatformOrNull()?.let { OnlineMusicRepository.invalidateTrackUrl(it, item.trackId) }
        playQueueItem(item, autoAdvance = autoAdvance, resumePositionMs = savedPositionMs, isRecoveryAttempt = true)
    }

    private fun handlePlaybackFailure(
        item: PlayQueueItem,
        gen: Long,
        errorCode: MusicErrorCode,
        message: String,
        autoAdvance: Boolean,
    ) {
        if (gen != mediaGeneration) return
        progressJob?.cancel()
        watchdogJob?.cancel()
        releaseExoPlayer()
        releaseLocks()
        abandonAudioFocus()
        waitingForNetworkRecovery = playIntent && errorCode.isTransientRecoverable && !item.isLocal
        playIntent = false
        pausedByTransientFocus = false

        val st = MusicPlayerController.mutableState.value
        if (errorCode != MusicErrorCode.CANCELLED && MusicStabilityPolicy.shouldAutoSkipAfterFailure(autoAdvance, consecutiveAutoSkips, st.queueItems.size)) {
            consecutiveAutoSkips++
            val advanced = advanceQueueItem(st.queueItems, st.currentQueueEntryId, st.repeatMode, forward = true, userTriggered = true)
            if (advanced.nextItem != null && advanced.nextItem.queueEntryId != item.queueEntryId) {
                MusicPlayerController.mutableState.update {
                    it.copy(
                        queueItems = advanced.nextQueue,
                        queueIds = advanced.nextQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
                        recoveryNotice = "已跳过暂不可播曲目「${item.title}」",
                    )
                }
                playQueueItem(advanced.nextItem, autoAdvance = true, resumePositionMs = 0)
                return
            }
        }

        // 手动点播失败或达到连续跳过上限：保留通知栏与播控条，不直接 stopSelf() 剥夺用户切歌控制权
        MusicPlayerController.mutableState.update {
            it.copy(
                trackId = item.trackId,
                source = item.source,
                currentQueueEntryId = item.queueEntryId,
                title = item.title,
                artist = item.artist,
                album = item.album,
                isPlaying = false,
                isPreparing = false,
                isRecovering = false,
                recoveryNotice = null,
                error = message,
            )
        }
        updateMediaPlaybackState(PlaybackState.STATE_ERROR, 0L)
        updateNotificationAndSession()
    }

    private fun loadCoverAsync(coverFile: String, coverUrl: String, fallbacks: List<String>, gen: Long) {
        val key = "$coverFile|$coverUrl|$fallbacks"
        if (key == currentCoverKey && currentCoverBitmap != null && !currentCoverBitmap!!.isRecycled) return
        coverJob?.cancel()
        coverJob = serviceScope.launch {
            val result = withContext(Dispatchers.IO) {
                when {
                    coverFile.isNotBlank() -> {
                        val bmp = loadTrackCoverBitmapBlocking(applicationContext, coverFile, 256)
                        val pal = bmp?.let { extractRhythmDualPalette(it) }
                        bmp to pal
                    }
                    coverUrl.isNotBlank() || fallbacks.isNotEmpty() -> {
                        val bmp = OnlineImageCache.loadBlocking(coverUrl, 320, fallbacks)
                        val pal = OnlineImageCache.getPaletteSync(coverUrl) ?: bmp?.let { extractRhythmDualPalette(it) }
                        bmp to pal
                    }
                    else -> null to null
                }
            }
            if (gen != mediaGeneration) return@launch
            currentCoverKey = key
            currentCoverBitmap = result.first
            val pal = result.second
            if (pal != null && pal.primaryArgb != 0L) {
                MusicPlayerController.mutableState.update { st ->
                    st.copy(
                        accentArgb = if (st.accentArgb != 0L) st.accentArgb else pal.primaryArgb,
                        secondaryAccentArgb = if (st.secondaryAccentArgb != 0L) st.secondaryAccentArgb else pal.secondaryArgb,
                    )
                }
            }
            val st = MusicPlayerController.mutableState.value
            updateMediaMetadata(st.title, st.artist, st.album, st.durationMs.toLong(), result.first)
            updateNotificationAndSession()
        }
    }

    private fun loadOnlineLyricsAsync(item: PlayQueueItem, gen: Long) {
        val platform = item.source.toPlatformOrNull() ?: return
        lyricJob?.cancel()
        lyricJob = serviceScope.launch {
            val lrc = OnlineMusicRepository.fetchOnlineLyrics(store, platform, item.trackId)
            if (gen != mediaGeneration) return@launch
            if (lrc.isNotBlank()) {
                MusicPlayerController.mutableState.update { it.copy(onlineLyrics = lrc) }
            }
        }
    }

    private fun recordTrackPlayed(item: PlayQueueItem, durationMs: Int, incrementCount: Boolean) {
        if (!item.isLocal && !incrementCount) return
        serviceScope.launch(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            runCatching {
                store.write {
                    if (item.isLocal) {
                        entry(item.trackId)?.takeIf { it.kind == Kind.TRACK }?.let { current ->
                            val nextDuration = if (durationMs > 0) durationMs.toLong() else current.amount
                            save(current.copy(amount = nextDuration, reminder = now.toString(), updatedAt = now))
                        }
                    }
                    if (incrementCount) {
                        incrementMusicPlayCount(item.compositeKey)
                    }
                }
            }
        }
    }

    private fun toggleFavoriteCurrent() {
        val st = MusicPlayerController.mutableState.value
        if (st.trackId.isEmpty()) return
        val nextFav = !st.isFavorite
        MusicPlayerController.mutableState.update { it.copy(isFavorite = nextFav) }
        updateNotificationAndSession()
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                if (st.source == MusicTrackSource.LOCAL) {
                    store.write {
                        entry(st.trackId)?.takeIf { it.kind == Kind.TRACK }?.let { current ->
                            val now = System.currentTimeMillis()
                            save(current.copy(flag = nextFav, updatedAt = now))
                            val key = "${MusicTrackSource.LOCAL.code}:${st.trackId}"
                            if (nextFav) recordFavoriteOrderAdded(listOf(key), nowMillis = now)
                            else recordFavoriteOrderRemoved(setOf(key))
                        }
                    }
                } else {
                    store.write {
                        val track = st.queueItems.firstOrNull { it.queueEntryId == st.currentQueueEntryId }
                            ?.onlineTrackSnapshot() ?: OnlineMusicTrack(
                                st.source, st.trackId, st.title.ifBlank { st.source.label },
                                st.artist, st.album, st.durationMs.toLong(), st.coverUrl,
                            )
                        if (nextFav) updateOnlineFavorites(added = listOf(track))
                        else updateOnlineFavorites(removed = setOf(track.compositeKey))
                    }
                }
            }
        }
    }

    private fun persistPlaybackSessionAsync() {
        val st = MusicPlayerController.mutableState.value
        val session = MusicPlaybackSession(
            currentQueueEntryId = st.currentQueueEntryId,
            repeatMode = st.repeatMode,
            queueItems = st.queueItems,
        )
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                val encoded = encodePlaybackSession(session)
                store.write { option(MUSIC_LAST_SESSION_OPTION, encoded) }
            }
        }
    }

    private fun resumeOrReplay() {
        val st = MusicPlayerController.mutableState.value
        val player = exoPlayer
        if (st.isPreparing || loadJob?.isActive == true) {
            playIntent = requestAudioFocus()
            player?.playWhenReady = playIntent
        } else if (player != null && st.error == null && player.playbackState != Player.STATE_IDLE) {
            resumePlayback()
        } else {
            val target = currentActiveItem
                ?: st.queueItems.firstOrNull { it.queueEntryId == st.currentQueueEntryId }
                ?: st.queueItems.firstOrNull()
            if (target != null) {
                consecutiveAutoSkips = 0
                playQueueItem(target, autoAdvance = false, resumePositionMs = st.positionMs)
            }
        }
    }

    private fun resumePlayback() {
        val player = exoPlayer ?: return
        if (!requestAudioFocus()) return
        playIntent = true
        runCatching {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
            player.playWhenReady = true
            player.play()
            MusicPlayerController.mutableState.update { it.copy(isPlaying = true, error = null) }
            acquireLocks()
            promoteToForeground()
            updateNotificationAndSession()
            startProgressLoop(mediaGeneration)
        }
    }

    private fun pausePlayback() {
        waitingForNetworkRecovery = false
        playIntent = false
        progressJob?.cancel()
        watchdogJob?.cancel()
        val pos = runCatching {
            exoPlayer?.let { p ->
                p.playWhenReady = false
                if (p.isPlaying) p.pause()
                p.currentPosition.toInt().coerceAtLeast(0)
            }
        }.getOrNull()
        releaseLocks()
        MusicPlayerController.mutableState.update {
            it.copy(isPlaying = false, isPreparing = false, isRecovering = false, recoveryNotice = null, positionMs = pos ?: it.positionMs)
        }
        updateNotificationAndSession()
    }

    private fun seekPlayback(targetMs: Int) {
        val player = exoPlayer ?: return
        val current = MusicPlayerController.mutableState.value
        if (current.isPreparing || current.error != null) return
        val clamped = targetMs.coerceIn(0, current.durationMs.coerceAtLeast(0))
        runCatching {
            player.seekTo(clamped.toLong())
            MusicPlayerController.mutableState.update { it.copy(positionMs = clamped) }
            updateNotificationAndSession()
        }
    }

    private fun skip(forward: Boolean, userTriggered: Boolean) {
        val st = MusicPlayerController.mutableState.value
        val advanced = advanceQueueItem(
            queue = st.queueItems,
            currentQueueEntryId = st.currentQueueEntryId,
            mode = st.repeatMode,
            forward = forward,
            userTriggered = userTriggered,
        )
        if (advanced.nextQueue != st.queueItems) {
            MusicPlayerController.mutableState.update {
                it.copy(
                    queueItems = advanced.nextQueue,
                    queueIds = advanced.nextQueue.filter { q -> q.isLocal }.map { q -> q.trackId },
                )
            }
        }
        advanced.nextItem?.let { nextItem ->
            playQueueItem(nextItem, autoAdvance = !userTriggered, resumePositionMs = 0)
        }
    }

    private fun stopAndRelease() {
        mediaGeneration++
        playbackAttempt++
        cancelPlaybackCoroutines()
        releaseExoPlayer()
        releaseLocks()
        abandonAudioFocus()
        playIntent = false
        pausedByTransientFocus = false
        waitingForNetworkRecovery = false
        currentActiveItem = null
        MusicPlayerController.mutableState.update {
            PlaybackStateSnapshot(repeatMode = it.repeatMode, queueIds = it.queueIds, queueItems = it.queueItems)
        }
        updateMediaPlaybackState(PlaybackState.STATE_STOPPED, 0L)
        if (inForeground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        notificationManager.cancel(MUSIC_NOTIFICATION_ID)
        stopSelf()
    }

    private fun startProgressLoop(gen: Long) {
        progressJob?.cancel()
        progressJob = serviceScope.launch {
            while (isActive && gen == mediaGeneration) {
                val player = exoPlayer
                val current = MusicPlayerController.mutableState.value
                if (player == null || !current.isPlaying) break
                val pos = runCatching { player.currentPosition.toInt().coerceAtLeast(0) }.getOrNull()
                val buf = runCatching { player.bufferedPosition.toInt().coerceAtLeast(0) }.getOrNull()
                if (pos != null && (pos != current.positionMs || (buf != null && buf != current.bufferedPositionMs))) {
                    MusicPlayerController.mutableState.update {
                        it.copy(positionMs = pos, bufferedPositionMs = buf ?: it.bufferedPositionMs)
                    }
                }
                delay(250L)
            }
        }
    }

    private fun releaseExoPlayer() {
        exoPlayer?.let { player ->
            runCatching { player.stop() }
            runCatching { player.release() }
        }
        exoPlayer = null
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Hourchord:MusicPlayback")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) wakeLock?.acquire(4L * 60L * 60L * 1000L)
        }
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(WifiManager::class.java)
                val mode = if (Build.VERSION.SDK_INT >= 29) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "Hourchord:MusicWifi")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) wifiLock?.acquire()
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    private fun registerNetworkRecoveryCallback() {
        val cm = connectivityManager ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                serviceScope.launch {
                    val item = currentActiveItem ?: return@launch
                    val st = MusicPlayerController.mutableState.value
                    if (waitingForNetworkRecovery && st.error != null &&
                        MusicStabilityPolicy.shouldAttemptInPlaceRecovery(!item.isLocal, recoveryAttempts, null)
                    ) {
                        waitingForNetworkRecovery = false
                        recoveryAttempts++
                        playQueueItem(
                            item = item,
                            autoAdvance = false,
                            resumePositionMs = pendingRecoveryPositionMs.coerceAtLeast(st.positionMs),
                            isRecoveryAttempt = true,
                        )
                    }
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    private fun unregisterNetworkRecoveryCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val attrs = PlatformAudioAttributes.Builder()
            .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        audioFocusRequest = req
        val granted = audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        hasAudioFocus = granted
        return granted
    }

    private fun abandonAudioFocus() {
        audioFocusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        audioFocusRequest = null
        hasAudioFocus = false
    }

    private fun ensureNotificationChannel() {
        notificationManager.createNotificationChannel(
            NotificationChannel(MUSIC_CHANNEL, "音乐播放", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                setSound(null, null)
            },
        )
    }

    private fun promoteToForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(MUSIC_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(MUSIC_NOTIFICATION_ID, notification)
        }
        inForeground = true
    }

    private fun updateNotificationAndSession() {
        val state = MusicPlayerController.mutableState.value
        val pbState = when {
            state.error != null -> PlaybackState.STATE_ERROR
            state.isPreparing || state.isRecovering -> PlaybackState.STATE_BUFFERING
            state.isPlaying -> PlaybackState.STATE_PLAYING
            state.trackId.isNotEmpty() -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        updateMediaPlaybackState(pbState, state.positionMs.toLong())
        if (inForeground && state.trackId.isNotEmpty()) {
            notificationManager.notify(MUSIC_NOTIFICATION_ID, buildNotification())
        }
    }

    private fun updateMediaMetadata(
        title: String,
        artist: String,
        album: String = "",
        durationMs: Long = 0L,
        coverBitmap: Bitmap? = currentCoverBitmap,
    ) {
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title.ifBlank { "时弦音乐" })
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist.ifBlank { "本地音频" })
            .apply {
                if (album.isNotBlank()) putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                if (durationMs > 0) putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                if (coverBitmap != null && !coverBitmap.isRecycled) {
                    putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, coverBitmap)
                }
            }
            .build()
        mediaSession.setMetadata(meta)
    }

    /**
     * 同步为 Android 13–16 系统媒体面板注册左右对称 CustomAction（左：收藏，右：关闭），
     * 配合标准上一首 / 播放暂停 / 下一首，确保各厂商通知中心 5 键整体居中对齐。
     */
    private fun updateMediaPlaybackState(state: Int, positionMs: Long) {
        val snapshot = MusicPlayerController.mutableState.value
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP

        val favIconRes = if (snapshot.isFavorite) R.drawable.ic_media_fav_filled else R.drawable.ic_media_fav
        val favLabel = if (snapshot.isFavorite) "取消收藏" else "收藏"

        val pbBuilder = PlaybackState.Builder()
            .setActions(actions)
            .setState(state, positionMs, if (state == PlaybackState.STATE_PLAYING) 1.0f else 0f)
            .addCustomAction(
                PlaybackState.CustomAction.Builder(ACTION_TOGGLE_FAVORITE, favLabel, favIconRes).build(),
            )
            .addCustomAction(
                PlaybackState.CustomAction.Builder(ACTION_STOP, "停止", R.drawable.ic_media_close).build(),
            )
        mediaSession.setPlaybackState(pbBuilder.build())
    }

    /**
     * 通知中心 5 键对称布局（解决原 4 键偏左不居中，并在最左侧加入收藏按键）：
     * [0] 收藏/取消收藏 | [1] 上一首 | [2] 播放/暂停 | [3] 下一首 | [4] 关闭
     * Compact View 取 (1, 2, 3) 居中三键；展开态 5 键满铺对称居中。
     */
    private fun buildNotification(): Notification {
        val state = MusicPlayerController.mutableState.value
        val openApp = Intent(this, MainActivity::class.java).apply {
            action = OPEN_MUSIC
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this, 10, openApp, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun serviceAction(code: Int, actionName: String, iconRes: Int, label: String): Notification.Action {
            val pi = PendingIntent.getService(
                this,
                code,
                Intent(this, MusicPlaybackService::class.java).setAction(actionName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Action.Builder(Icon.createWithResource(this, iconRes), label, pi).build()
        }

        val favAction = if (state.isFavorite) {
            serviceAction(15, ACTION_TOGGLE_FAVORITE, R.drawable.ic_media_fav_filled, "取消收藏")
        } else {
            serviceAction(15, ACTION_TOGGLE_FAVORITE, R.drawable.ic_media_fav, "收藏")
        }
        val toggleAction = if (state.isPlaying) {
            serviceAction(12, ACTION_TOGGLE, R.drawable.ic_media_pause, "暂停")
        } else {
            serviceAction(12, ACTION_TOGGLE, R.drawable.ic_media_play, "播放")
        }

        return Notification.Builder(this, MUSIC_CHANNEL)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(state.title.ifBlank { "时弦音乐" })
            .setContentText(state.error ?: state.recoveryNotice ?: state.artist.ifBlank { "本地音频" })
            .apply {
                currentCoverBitmap?.takeUnless { it.isRecycled }?.let { setLargeIcon(it) }
            }
            .setContentIntent(contentIntent)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(state.isPlaying || state.isPreparing || state.isRecovering)
            .addAction(favAction)
            .addAction(serviceAction(11, ACTION_PREV, R.drawable.ic_media_prev, "上一首"))
            .addAction(toggleAction)
            .addAction(serviceAction(13, ACTION_NEXT, R.drawable.ic_media_next, "下一首"))
            .addAction(serviceAction(14, ACTION_STOP, R.drawable.ic_media_close, "停止"))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(1, 2, 3),
            )
            .build()
    }
}
