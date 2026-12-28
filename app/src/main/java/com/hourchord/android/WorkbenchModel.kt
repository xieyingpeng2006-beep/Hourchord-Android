package com.hourchord.android

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Defer OkHttp/TLS setup until a request needs it, including requests started on the UI thread.
internal suspend fun <T> Lazy<T>.forRequest(): T =
    if (isInitialized()) value else withContext(Dispatchers.IO) { value }

class WorkbenchModel(app: Application, private val savedState: SavedStateHandle) : AndroidViewModel(app) {
    private val store = Store.get(app)
    private val wallpaperMutex = Mutex()
    private val weatherMutex = Mutex()
    private val mutableCalendarWeatherState = MutableStateFlow(CalendarWeatherUiState())
    internal val calendarWeatherState = mutableCalendarWeatherState.asStateFlow()
    private val reminderScheduler = ReminderScheduler(app)
    private val client = lazy { ModelClient() }
    private val usageQuotaClient by lazy { UsageCenterClient() }
    private val quotaMutexes by lazy { UsageProviderId.officialProviders.associateWith { Mutex() } }
    private val mutableRefreshingQuotas = MutableStateFlow<Set<UsageProviderId>>(emptySet())
    internal val refreshingQuotaProviders = mutableRefreshingQuotas.asStateFlow()
    private val modelCatalog = lazy { ModelCatalog() }
    private val syncClient = lazy { SyncClient() }
    val data = store.state
    private val mutableNotice = MutableStateFlow<String?>(null)
    val notice = mutableNotice.asStateFlow()
    private val mutableNoticeBanner = MutableStateFlow<NoticeBanner?>(null)
    internal val noticeBanner = mutableNoticeBanner.asStateFlow()
    private var activeUndoToken: ProposalUndoToken? = null
    private var undoExpiry: Job? = null
    private val mutableSending = MutableStateFlow(false)
    val sending = mutableSending.asStateFlow()
    private var activeSendJob: Job? = null
    private val mutableMotion = MutableStateFlow(WhaleMotion.IDLE)
    val motion = mutableMotion.asStateFlow()
    private val mutableTesting = MutableStateFlow(false)
    val testing = mutableTesting.asStateFlow()
    private val mutableSyncing = MutableStateFlow<String?>(null)
    val syncing = mutableSyncing.asStateFlow()
    private val mutableCalendarViewLink = MutableStateFlow<CalendarViewLink?>(null)
    internal val calendarViewLink = mutableCalendarViewLink.asStateFlow()
    internal fun openCalendarViewLink(link: CalendarViewLink) { mutableCalendarViewLink.value = link }
    internal fun consumeCalendarViewLink(link: CalendarViewLink) { mutableCalendarViewLink.compareAndSet(link, null) }

    internal suspend fun resolveCalendarViewLink(link: CalendarViewLink, zone: java.time.ZoneId): SourcedCalendarOccurrence? {
        val context = getApplication<Application>()
        if (!context.hasCalendarReadPermission()) return null
        return try {
            SystemCalendarReader(context).findEvent(link, zone)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    internal fun copySystemCalendarItem(item: SourcedCalendarOccurrence, zone: java.time.ZoneId) = launch {
        val copy = item.toLocalCalendarCopy(zone, System.currentTimeMillis())
        var inserted = false
        store.write(scheduledWorkChanged = true) {
            if (entry(copy.id) == null) {
                save(copy)
                recordLocalSyncChange(copy, deleted = false, now = copy.updatedAt)
                inserted = true
            }
        }
        val name = if (copy.kind == Kind.TODO) "本机待办" else "本机日程"
        notify(if (inserted) "已复制为$name" else "这条记录已复制为$name")
    }

    private val mutableReminderLink = MutableStateFlow<String?>(null)
    val reminderLink = mutableReminderLink.asStateFlow()
    private val mutableMusicLink = MutableStateFlow(false)
    val musicLink = mutableMusicLink.asStateFlow()
    private val mutablePendingVoiceChat = MutableStateFlow(false)
    val pendingVoiceChat = mutablePendingVoiceChat.asStateFlow()
    private val mutablePendingTextChat = MutableStateFlow(false)
    val pendingTextChat = mutablePendingTextChat.asStateFlow()
    private val mutablePendingPrefillPrompt = MutableStateFlow<String?>(null)
    val pendingPrefillPrompt = mutablePendingPrefillPrompt.asStateFlow()
    private val mutableVoiceOverlayActive = MutableStateFlow(false)
    val voiceOverlayActive = mutableVoiceOverlayActive.asStateFlow()
    private val mutableModelSwitch = MutableStateFlow<ModelSwitch?>(null)
    internal val modelSwitch = mutableModelSwitch.asStateFlow()
    private var applyingModelSwitch = false
    private val mutableChatTarget = MutableStateFlow<String?>(null)
    val chatTarget = mutableChatTarget.asStateFlow()
    private val mutableBackupRestore = MutableStateFlow<BackupRestoreState>(BackupRestoreState.Idle)
    internal val backupRestore = mutableBackupRestore.asStateFlow()
    private val mutableMusicBusyPlatform = MutableStateFlow<MusicPlatform?>(null)
    val musicBusyPlatform = mutableMusicBusyPlatform.asStateFlow()
    private val mutableAudioTranscribingId = MutableStateFlow<String?>(null)
    val audioTranscribingId = mutableAudioTranscribingId.asStateFlow()
    private val musicVerificationInFlight = mutableSetOf<MusicPlatform>()

    // Hand the first read to the first resume only. A failed load must not suppress the reminder check.
    private var startupLoad: Deferred<Snapshot?>? = viewModelScope.async {
        try {
            store.load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notify("本机操作未完成，请重试。")
            null
        }
    }

    init {
        launch {
            var previewScopes: Pair<Boolean, Boolean>? = null
            store.state.collect { snap ->
                val scopes = snap?.let { it.allowsAgent(AgentScope.SOCIAL_READ) to it.allowsAgent(AgentScope.NOTIFICATION_READ) }
                if (scopes != previewScopes) {
                    NotificationStore.clearPreviews()
                    previewScopes = scopes
                }
                if (snap != null) syncNotificationListenerState(snap)
            }
        }
        launch {
            AudioJournalState.completed.collect { item ->
                saveCompletedAudioJournal(item)
            }
        }
    }

    fun syncNotificationListenerState(snapshot: Snapshot? = data.value) {
        val app = getApplication<Application>()
        val active = NotificationListenerAccess.granted(app) &&
            snapshot?.isAppPermissionLocallyDisabled(PERM_KEY_NOTIFICATION_LISTENER) != true
        NotificationListenerAccess.setCollecting(active)
    }

    private suspend fun saveCompletedAudioJournal(item: AudioJournalCompleted) {
        val zone = ZoneId.systemDefault()
        val zdt = Instant.ofEpochMilli(item.startedAtMillis).atZone(zone)
        val clock = zdt.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))
        val dur = formatAudioDuration(item.durationMillis)
        store.write {
            save(
                Entry(
                    kind = Kind.JOURNAL,
                    title = "录音笔记 $clock",
                    body = "录音时长 $dur",
                    tag = "$AUDIO_JOURNAL_TAG_PREFIX${item.fileName}",
                    day = zdt.toLocalDate().toString(),
                    createdAt = item.startedAtMillis,
                ),
            )
        }
        notify("已保存录音笔记")
    }

    fun transcribeAudioJournal(entry: Entry) = launch {
        if (mutableAudioTranscribingId.value != null) return@launch
        val app = getApplication<Application>()
        val file = audioJournalFile(app, entry.tag)
        if (file == null || !file.exists()) {
            notify("找不到录音文件，无法转写")
            return@launch
        }
        mutableAudioTranscribingId.value = entry.id
        val mode = data.value?.voiceLanguageMode() ?: VoiceLanguageMode.ZH_PRIMARY
        val res = try {
            transcribeAudioJournalFile(app, file, mode)
        } finally {
            mutableAudioTranscribingId.compareAndSet(entry.id, null)
        }
        res.onSuccess { text ->
            if (text.isBlank()) {
                notify("未识别到有效语音内容")
            } else {
                val newBody = buildString {
                    val base = entry.body.trim()
                    if (base.isNotEmpty()) {
                        append(base)
                        append("\n\n")
                    }
                    append("转写：")
                    append(text)
                }
                store.write {
                    val latest = entry(entry.id) ?: return@write
                    save(latest.copy(body = newBody, updatedAt = System.currentTimeMillis()))
                }
                notify("已完成离线转写")
            }
        }.onFailure {
            notify(it.message ?: "语音转写失败")
        }
    }

    fun recordDeviceAudit(title: String, detail: String, target: Entry? = null) = launch {
        store.write {
            save(
                Entry(
                    Kind.AUDIT,
                    title,
                    detail,
                    tag = target?.kind?.name.orEmpty(),
                    parent = target?.id.orEmpty(),
                ),
            )
        }
    }

    fun refresh() = launch { store.load() }
    fun refreshReminders() = launch {
        val load = startupLoad
        startupLoad = null
        store.refreshScheduledWork(load?.await())
    }
    fun openReminderLink(id: String) { mutableReminderLink.value = id }
    fun takeReminderLink(id: String) { mutableReminderLink.compareAndSet(id, null) }
    fun openMusicLink() { mutableMusicLink.value = true }
    fun consumeMusicLink() { mutableMusicLink.compareAndSet(true, false) }
    fun requestVoiceChat() {
        mutablePendingTextChat.value = false
        mutablePendingVoiceChat.value = true
    }
    fun consumeVoiceChat() { mutablePendingVoiceChat.compareAndSet(true, false) }
    fun requestTextChat() {
        mutablePendingVoiceChat.value = false
        mutablePendingTextChat.value = true
    }
    fun consumeTextChat(): Boolean = mutablePendingTextChat.compareAndSet(true, false)
    fun prefillChatPrompt(text: String) {
        mutablePendingPrefillPrompt.value = text
    }
    fun consumePrefillPrompt(): String? {
        val current = mutablePendingPrefillPrompt.value
        mutablePendingPrefillPrompt.value = null
        return current
    }
    fun setVoiceOverlayActive(active: Boolean) { mutableVoiceOverlayActive.value = active }
    private fun discardUndo() {
        undoExpiry?.cancel()
        undoExpiry = null
        activeUndoToken = null
    }

    fun notify(text: String?) {
        discardUndo()
        mutableNotice.value = text
        mutableNoticeBanner.value = text?.let { NoticeBanner(it) }
    }

    internal fun clearNoticeBanner(banner: NoticeBanner) {
        if (mutableNoticeBanner.value == banner) notify(null)
    }

    private fun notifyUndo(message: String, undoItems: List<ProposalUndoItem>, accepted: Int = undoItems.size) {
        discardUndo()
        val excluded = accepted - undoItems.size
        val label = message + if (excluded > 0) "，其中 $excluded 项不可撤销" else ""
        if (undoItems.isEmpty()) {
            notify(label)
            return
        }
        val token = ProposalUndoToken(
            id = java.util.UUID.randomUUID().toString(),
            label = label,
            items = undoItems,
            createdAtMs = android.os.SystemClock.elapsedRealtime(),
            irreversibleCount = excluded,
        )
        activeUndoToken = token
        mutableNotice.value = label
        val banner = NoticeBanner(label, "撤销 ${undoItems.size} 项", token.id, token.expiresAtMs)
        mutableNoticeBanner.value = banner
        undoExpiry = viewModelScope.launch {
            kotlinx.coroutines.delay(PROPOSAL_UNDO_WINDOW_MS)
            clearNoticeBanner(banner)
        }
    }

    fun animate(motion: WhaleMotion) { mutableMotion.value = motion }
    fun endMotion(played: WhaleMotion) {
        if (mutableMotion.value == played && !played.loop) mutableMotion.value = WhaleMotion.IDLE
    }

    fun playRandomWhaleMotion(excludeCurrent: Boolean = true): WhaleMotion {
        val prefs = data.value?.whaleMotionPrefs() ?: WhaleMotionPrefs()
        val next = prefs.pickRandom(if (excludeCurrent) mutableMotion.value else null)
        mutableMotion.value = next
        return next
    }

    internal fun playIdleWhaleMotion() {
        if (mutableMotion.value != WhaleMotion.IDLE) return
        data.value?.whaleMotionPrefs()?.automaticActions()?.randomOrNull()?.let(::animate)
    }

    internal fun saveWhaleMotionPrefs(prefs: WhaleMotionPrefs, noticeText: String? = null) = launch {
        store.write { saveWhaleMotionPrefs(prefs) }
        if (!noticeText.isNullOrBlank()) notify(noticeText)
    }

    fun saveModelProfileOrder(orderedIds: List<String>) = launch {
        store.write { saveModelProfileOrder(orderedIds) }
    }

    fun setting(key: String, value: String) = launch {
        if (isRemoteScopeOptionKey(key)) cancelActiveSend()
        store.writeOption(key, value)
    }

    fun setAppPermissionEnabled(key: String, enabled: Boolean) = launch {
        if (!enabled) cancelActiveSend()
        store.writeOption("$APP_PERMISSION_DISABLED_PREFIX$key", if (enabled) "on" else "off")
    }

    internal fun saveLocationPrecision(mode: LocationPrecisionMode) = launch {
        cancelActiveSend()
        store.write { option(DEVICE_LOCATION_PRECISION_OPTION, mode.code) }
    }

    internal fun saveCalendarWeatherCity(city: WeatherCity, fromDeviceLocation: Boolean = false) = launch {
        store.write {
            option(CALENDAR_WEATHER_CITY_OPTION, city.encode())
            if (fromDeviceLocation) {
                option(DEVICE_LOCATION_LAST_OPTION, city.encode())
            }
        }
        mutableCalendarWeatherState.value = CalendarWeatherUiState()
        refreshCalendarWeather(force = true)
    }

    internal fun saveCalendarWeatherConfig(
        provider: WeatherProvider,
        qweatherHost: String,
        rawQweatherKey: String?,
        clearKey: Boolean,
    ) = launch {
        val cleanHost = qweatherHost.trim()
        val effectiveHost = if (cleanHost.isEmpty()) DEFAULT_QWEATHER_HOST else normalizeQweatherHost(cleanHost)
        if (effectiveHost == null) {
            notify("和风天气 Host 无效，请填写 qweather.com 或 qweatherapi.com 官方域名")
            return@launch
        }
        val cleanKey = rawQweatherKey?.trim().orEmpty()
        val encrypted = if (!clearKey && cleanKey.isNotEmpty()) {
            withContext(Dispatchers.IO) { KeyVault.encrypt(cleanKey) }
        } else null

        store.write {
            option(CALENDAR_WEATHER_PROVIDER_OPTION, provider.code)
            option(CALENDAR_WEATHER_QWEATHER_HOST_OPTION, effectiveHost)
            if (clearKey) {
                option(CALENDAR_WEATHER_QWEATHER_KEY_ENC_OPTION, "")
            } else if (encrypted != null) {
                option(CALENDAR_WEATHER_QWEATHER_KEY_ENC_OPTION, encrypted)
            }
        }
        mutableCalendarWeatherState.value = CalendarWeatherUiState()
        if (data.value?.weatherCity() != null) {
            refreshCalendarWeather(force = true)
        } else if (clearKey) {
            notify("已清除和风天气 API Key")
        } else {
            notify("天气配置已保存")
        }
    }

    internal fun clearCalendarWeatherCache() = launch {
        store.write { option(CALENDAR_WEATHER_CACHE_OPTION, "") }
        mutableCalendarWeatherState.value = CalendarWeatherUiState()
    }

    internal suspend fun searchWeatherCities(query: String): Result<List<WeatherCity>> {
        val snap = data.value
        val provider = snap?.weatherProvider() ?: WeatherProvider.OPEN_METEO
        val host = snap?.qweatherHost() ?: DEFAULT_QWEATHER_HOST
        val encKey = snap?.option(CALENDAR_WEATHER_QWEATHER_KEY_ENC_OPTION).orEmpty()
        val key = if (provider == WeatherProvider.QWEATHER && encKey.isNotBlank()) {
            withContext(Dispatchers.IO) { runCatching { KeyVault.decrypt(encKey) }.getOrDefault("") }
        } else ""
        return runCatching {
            CalendarWeatherClient.searchCities(query, provider, host, key)
        }
    }

    internal fun refreshCalendarWeather(force: Boolean = false) = launch {
        val snap = data.value ?: return@launch
        if (!snap.calendarWeatherEnabled()) return@launch
        val city = snap.weatherCity() ?: return@launch
        val provider = snap.weatherProvider()
        val now = System.currentTimeMillis()
        val existingCache = snap.weatherCache()
        if (!force && existingCache != null && existingCache.isFresh(now) &&
            existingCache.provider == provider && existingCache.cityName == city.name
        ) {
            return@launch
        }
        weatherMutex.withLock {
            val latest = data.value ?: return@withLock
            if (!latest.calendarWeatherEnabled()) return@withLock
            val latestCity = latest.weatherCity() ?: return@withLock
            val latestProvider = latest.weatherProvider()
            val latestHost = latest.qweatherHost()
            val encKey = latest.option(CALENDAR_WEATHER_QWEATHER_KEY_ENC_OPTION)
            mutableCalendarWeatherState.value = mutableCalendarWeatherState.value.copy(loading = true, error = null)
            try {
                val plainKey = if (latestProvider == WeatherProvider.QWEATHER) {
                    if (encKey.isBlank()) error("请先配置和风天气 API Key")
                    withContext(Dispatchers.IO) {
                        runCatching { KeyVault.decrypt(encKey) }.getOrNull().orEmpty()
                    }.also { if (it.isBlank()) error("和风天气 API Key 读取失败，请重新保存") }
                } else ""
                val (freshCache, notice) = CalendarWeatherClient.fetchForecast(
                    provider = latestProvider,
                    city = latestCity,
                    qweatherHost = latestHost,
                    qweatherApiKey = plainKey,
                )
                store.write { option(CALENDAR_WEATHER_CACHE_OPTION, freshCache.encode()) }
                mutableCalendarWeatherState.value = CalendarWeatherUiState(loading = false, error = null, notice = notice)
            } catch (cancelled: CancellationException) {
                mutableCalendarWeatherState.value = mutableCalendarWeatherState.value.copy(loading = false)
                throw cancelled
            } catch (err: Exception) {
                mutableCalendarWeatherState.value = CalendarWeatherUiState(
                    loading = false,
                    error = err.message ?: "无法获取天气预报，请检查网络或配置",
                    notice = null,
                )
            }
        }
    }

    internal fun setWallpaperPreset(target: WallpaperTarget, preset: WallpaperPreset) = launch {
        updateWallpaper(target) { it.copy(preset = preset) }
    }

    internal fun importWallpaper(target: WallpaperTarget, uri: Uri, onDone: () -> Unit) = launch {
        try {
            updateWallpaper(target, success = "${target.label}背景已更新") { current ->
                current.apply(withContext(Dispatchers.IO) { importWallpaperFile(getApplication(), uri) })
            }
        } finally {
            onDone()
        }
    }

    internal fun restoreWallpaper(target: WallpaperTarget) = launch {
        updateWallpaper(target, success = "已恢复${target.label}默认背景") { it.copy(active = null) }
    }

    internal fun reuseWallpaper(target: WallpaperTarget, fileName: String) = launch {
        updateWallpaper(target, success = "${target.label}背景已更新") { current ->
            val entry = current.history.firstOrNull { it.fileName == fileName }
            check(entry != null && wallpaperFile(getApplication(), fileName)?.isFile == true) { "这张历史背景已不可用" }
            current.apply(entry)
        }
    }

    internal fun forgetWallpaper(target: WallpaperTarget, fileName: String) = launch {
        updateWallpaper(target) { it.forget(fileName) }
    }

    private suspend fun updateWallpaper(
        target: WallpaperTarget,
        success: String? = null,
        transform: suspend (WallpaperSelection) -> WallpaperSelection,
    ) = wallpaperMutex.withLock {
        val app = getApplication<Application>()
        try {
            val current = WallpaperSelection.decode(data.value?.option(target.optionKey).orEmpty())
            val next = transform(current)
            if (next == current) return@withLock
            store.write { option(target.optionKey, next.encode()) }
            if (success != null) notify(success)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            notify((error as? IllegalArgumentException)?.message ?: (error as? IllegalStateException)?.message ?: "未能更新背景，请检查文件格式后重试")
        } finally {
            val saved = data.value?.appearance()
            if (saved != null) {
                val keep = saved.wallpapers.values.flatMap { listOfNotNull(it.active) + it.history }.mapTo(hashSetOf()) { it.fileName }
                withContext(Dispatchers.IO) { deleteUnusedWallpapers(app, keep) }
            }
        }
    }

    internal fun updateUserAvatar(
        uri: Uri,
        crop: AvatarCropSpec = AvatarCropSpec(),
        onDone: (Boolean) -> Unit = {},
    ) = launch {
        val app = getApplication<Application>()
        var ok = false
        try {
            val saved = withContext(Dispatchers.IO) {
                runCatching { saveCustomUserAvatar(app, uri, crop) }
            }
            val fileName = saved.getOrElse { err ->
                notify(err.message ?: "无法读取所选头像图片，请换一张图片重试。")
                return@launch
            }
            store.write { option(USER_AVATAR_OPTION, fileName) }
            withContext(Dispatchers.IO) { pruneOldUserAvatars(app, keepFileName = fileName) }
            notify("头像已更新")
            ok = true
        } finally {
            onDone(ok)
        }
    }

    fun resetUserAvatar() = launch {
        val app = getApplication<Application>()
        store.write { option(USER_AVATAR_OPTION, "") }
        withContext(Dispatchers.IO) { pruneOldUserAvatars(app, keepFileName = "") }
        notify("已恢复默认鲸鱼头像")
    }

    fun setSystemCalendar(connected: Boolean, onDone: (Boolean) -> Unit) = launch {
        var saved = false
        try {
            store.write { option(SYSTEM_CALENDAR_OPTION, if (connected) SYSTEM_CALENDAR_ALL else "") }
            saved = true
            if (!connected) notify("已断开系统日历。")
        } finally {
            onDone(saved)
        }
    }

    fun setSystemCalendarReadAll(readAll: Boolean) = launch {
        store.write { option(SYSTEM_CALENDAR_READ_ALL_OPTION, if (readAll) "on" else "off") }
    }
    fun changeDraft(session: String, value: String) = setting("draft.$session", value.take(6000))
    fun changeDraftAttachments(session: String, encoded: String) = setting("draft_attachments.$session", encoded)
    fun changeDraftFile(session: String, name: String, content: String, bytes: Long) = launch {
        store.write {
            option("draft_file.$session", name)
            option("draft_file_content.$session", content)
            option("draft_file_bytes.$session", bytes.toString())
        }
    }

    fun captureBrief(period: BriefPeriod, onDone: (Entry?) -> Unit) = launch {
        var report: Entry? = null
        try { report = store.captureBrief(period) } finally { onDone(report) }
    }

    fun pinBrief(id: String, onReady: () -> Unit) = launch {
        if (mutableSending.value) { notify("请等当前回复结束再切换简报。"); return@launch }
        var attached = false
        store.write {
            val report = entry(id)?.takeIf { it.kind == Kind.BRIEF } ?: return@write
            val session = data.value?.option("active_session")?.let { entry(it) }?.takeIf { it.kind == Kind.SESSION }
                ?: Entry(Kind.SESSION, report.title)
            save(session.copy(parent = report.id))
            option("active_session", session.id)
            attached = true
        }
        if (attached) {
            mutableChatTarget.value = null
            onReady()
        } else notify("这份简报已不可用。")
    }

    fun clearPinnedBrief(sessionId: String) = launch {
        store.write { entry(sessionId)?.takeIf { it.kind == Kind.SESSION }?.let { save(it.copy(parent = "")) } }
    }

    internal fun setMemorySharing(enable: Boolean, expected: Snapshot) = launch {
        if (!enable) cancelActiveSend()
        var saved = false
        store.write {
            val current = checkNotNull(data.value)
            if (enable && (current.activeModelProfile() != expected.activeModelProfile() ||
                    current.option(MEMORY_SHARE_REVISION) != expected.option(MEMORY_SHARE_REVISION) ||
                    current.authorizedMemories() != expected.authorizedMemories())) return@write
            option("remote_memory", if (enable) "on" else "off")
            bumpMemoryShareRevision()
            saved = true
        }
        notify(when {
            !saved -> "模型或授权范围已变化，请重新核对。"
            enable -> "已开启 API 记忆共享总开关"
            else -> "已关闭 API 记忆共享总开关"
        })
    }

    internal fun revokeMemorySharing() = launch {
        cancelActiveSend()
        store.write { resetMemorySharing(clearIndividual = true) }
        notify("已关闭总开关并撤销全部记忆的 API 授权。")
    }

    internal fun save(
        entry: Entry,
        originalMemory: Entry? = null,
        consent: MemoryConsent? = null,
        onDone: (Boolean) -> Unit = {},
    ) = launch {
        val body = if (entry.kind == Kind.JOURNAL) entry.body else entry.body.trim()
        val item = entry.copy(title = entry.title.trim(), body = body, updatedAt = System.currentTimeMillis())
        var saved = false
        try {
            require(item.title.isNotBlank())
            store.write(scheduledWorkChanged = item.kind.supportsReminders()) {
                val previous = entry(item.id)
                if (item.kind == Kind.MEMORY) {
                    if (!checkNotNull(data.value).canSaveMemory(item, originalMemory, previous, consent)) return@write
                    if (previous?.flag == true || item.flag) bumpMemoryShareRevision()
                    if (previous?.flag == true) cancelActiveSend()
                }
                val persisted = if (item.kind.supportsReminders()) item.withReminderTimestamp(previous, item.updatedAt) else item
                save(persisted)
                saveNextTodoOccurrence(previous, persisted)
                if (SyncScope.forKind(persisted.kind) != null &&
                    (previous == null || SyncPayload.fromEntry(previous) != SyncPayload.fromEntry(persisted))
                ) {
                    recordLocalSyncChange(persisted, deleted = false, now = persisted.updatedAt)
                }
                if (item.kind == Kind.TASK) save(audit(item, if (previous == null) "创建任务" else "编辑任务"))
                if (item.kind == Kind.MEMORY) save(audit(item, if (previous == null) "手动登记记忆" else "更新记忆"))
                if (item.kind == Kind.ACCOUNT) save(audit(item, if (previous == null) "创建账户" else "更新账户"))
                saved = true
            }
            if (!saved) notify("这条记忆或共享授权已变化，请返回后重新打开。")
        } finally {
            onDone(saved)
        }
    }

    fun setTodoCompleted(id: String, completed: Boolean) = launch {
        store.write(scheduledWorkChanged = true) {
            entry(id)?.takeIf { it.kind == Kind.TODO && it.flag != completed }?.let { current ->
                val now = System.currentTimeMillis()
                val updated = current.copy(flag = completed, updatedAt = now)
                save(updated)
                saveNextTodoOccurrence(current, updated)
                recordLocalSyncChange(updated, deleted = false, now = now)
            }
        }
    }

    fun toggleTodoStep(id: String, stepIndex: Int, completed: Boolean) = launch {
        store.write {
            entry(id)?.takeIf { it.kind == Kind.TODO }?.let { current ->
                val details = current.todoDetails()
                if (stepIndex !in details.steps.indices) return@let
                val step = details.steps[stepIndex]
                if (step.completed == completed) return@let
                val nextSteps = details.steps.toMutableList().apply { set(stepIndex, step.copy(completed = completed)) }
                val now = System.currentTimeMillis()
                val updated = current.copy(tag = details.copy(steps = nextSteps).encode(), updatedAt = now)
                save(updated)
                recordLocalSyncChange(updated, deleted = false, now = now)
            }
        }
    }

    private fun android.database.sqlite.SQLiteDatabase.saveNextTodoOccurrence(previous: Entry?, updated: Entry): Entry? {
        if (updated.kind != Kind.TODO || !updated.flag || previous?.flag != false) return null
        val next = updated.nextTodoOccurrence(LocalDate.now(), updated.updatedAt) ?: return null
        if (entry(next.id) != null) return null
        save(next)
        recordLocalSyncChange(next, deleted = false, now = next.updatedAt)
        return next
    }

    fun readReminder(id: String) = launch {
        store.write { entry(id)?.takeIf { it.kind == Kind.REMINDER && !it.flag }?.let { save(it.copy(flag = true)) } }
        reminderScheduler.dismiss(id)
    }

    fun saveAutomation(item: Entry, onDone: (Boolean) -> Unit) = launch {
        var saved = false
        try {
            val rule = requireNotNull(AutomationRule.from(item))
            val title = item.title.trim()
            require(title.isNotEmpty())
            val now = System.currentTimeMillis()
            store.write(scheduledWorkChanged = true) {
                val previous = entry(item.id)
                if (item.flag && rule.cadence == AutomationCadence.ONCE && rule.first <= java.time.LocalDateTime.now() &&
                    (previous == null || !previous.flag || previous.day != item.day || previous.body != item.body || previous.tag != item.tag)) {
                    return@write
                }
                save(item.copy(title = title, updatedAt = now).withAutomationActivation(previous, now))
                saved = true
            }
            if (!saved) notify("请为仅一次的任务选择未来时间。")
        } finally {
            onDone(saved)
        }
    }

    fun runAutomation(id: String, onDone: (Entry?) -> Unit) = launch {
        var result: Entry? = null
        try { result = store.runAutomation(id) } finally { onDone(result) }
    }

    fun readAllReminders() = launch {
        var dismissed = emptyList<String>()
        store.write {
            dismissed = data.value?.get(Kind.REMINDER).orEmpty().filterNot { it.flag }.map { receipt ->
                save(receipt.copy(flag = true))
                receipt.id
            }
        }
        dismissed.forEach(reminderScheduler::dismiss)
    }

    fun completeLegacyEvent(event: Entry) = launch {
        store.write(scheduledWorkChanged = true) {
            val current = entry(event.id)?.takeIf { it.kind == Kind.EVENT } ?: return@write
            val now = System.currentTimeMillis()
            val converted = current.toTodoDraftFromEvent(now).copy(flag = true)
            save(converted)
            saveNextTodoOccurrence(converted.copy(flag = false), converted)
            recordLocalSyncChange(converted, deleted = false, now = now)
            delete("entries", "id = ?", arrayOf(current.id))
            delete("entries", "parent = ? AND kind = ?", arrayOf(current.id, Kind.REMINDER.name))
            recordLocalSyncChange(current, deleted = true, now = now)
        }
        notify("已标记完成并转为待办记录")
    }

    fun delete(target: Entry) = launch {
        if (target.kind == Kind.SESSION || (target.kind == Kind.MEMORY && target.flag)) {
            cancelActiveSend()
        }
        var dismissed = emptyList<String>()
        var releasedUris = emptyList<Uri>()
        var removedMessageIds = emptyList<String>()
        var deleteAudioTag: String? = null
        var syncTrackQueue = false
        store.write(scheduledWorkChanged = target.kind.supportsReminders() || target.kind == Kind.AUTOMATION) {
            val current = entry(target.id) ?: return@write
            delete("entries", "id = ?", arrayOf(current.id))
            if (current.kind.supportsReminders()) {
                dismissed = data.value?.get(Kind.REMINDER).orEmpty().filter { it.parent == current.id }.map { it.id }
                delete("entries", "parent = ? AND kind = ?", arrayOf(current.id, Kind.REMINDER.name))
            }
            when (current.kind) {
                Kind.SESSION -> {
                    val sessionMessages = data.value?.get(Kind.MESSAGE).orEmpty().filter { it.parent == current.id }
                    removedMessageIds = sessionMessages.map { it.id }
                    val mediaEntries = data.value?.get(Kind.MESSAGE).orEmpty().filter { it.tag in CHAT_MEDIA_MESSAGE_TAGS }
                    val stillUsed = mediaEntries.filter { it.parent != current.id }.mapTo(hashSetOf()) { it.body }
                    releasedUris = mediaEntries.filter { it.parent == current.id && it.body !in stillUsed }.map { Uri.parse(it.body) }.distinct()
                    removeChatProposals(current.id)
                    delete("entries", "parent = ? AND kind = ?", arrayOf(current.id, Kind.MESSAGE.name))
                    clearChatOptions(chatSessionKeys(current.id))
                    if (data.value?.option("active_session") == current.id) option("active_session", "")
                }
                Kind.MEMORY -> {
                    if (current.flag) bumpMemoryShareRevision()
                    clearMemoryRelations(current)
                    recordLocalSyncChange(current, deleted = true, now = System.currentTimeMillis())
                }
                Kind.BRIEF -> {
                    val unpin = android.content.ContentValues().apply { put("parent", "") }
                    update("entries", unpin, "kind = ? AND parent = ?", arrayOf(Kind.SESSION.name, current.id))
                }
                Kind.ACCOUNT -> {
                    val now = System.currentTimeMillis()
                    moveFinanceAccountLinks(current.id, now)
                    save(audit(current, "删除账户"))
                    recordLocalSyncChange(current, deleted = true, now = now)
                }
                Kind.TRACK -> {
                    delete("options", "key = ?", arrayOf("lyrics.${current.id}"))
                    delete("options", "key = ?", arrayOf("$MUSIC_LYRIC_OFFSET_PREFIX${current.id}"))
                    val currentPlaylists = parseLocalPlaylists(readOption(MUSIC_PLAYLISTS_OPTION))
                    val prunedPlaylists = currentPlaylists.map { pl ->
                        pruneLocalTracksFromPlaylist(pl, setOf(current.id))
                    }
                    if (prunedPlaylists != currentPlaylists) {
                        option(MUSIC_PLAYLISTS_OPTION, encodeLocalPlaylists(prunedPlaylists))
                    }
                    val savedTrackOrder = parseTrackOrder(readOption(MUSIC_TRACK_ORDER_OPTION))
                    if (current.id in savedTrackOrder) {
                        option(MUSIC_TRACK_ORDER_OPTION, encodeTrackOrder(savedTrackOrder.filterNot { it == current.id }))
                    }
                    recordFavoriteOrderRemoved(setOf("${MusicTrackSource.LOCAL.code}:${current.id}"))
                    val otherTracks = data.value?.get(Kind.TRACK).orEmpty().filter { it.id != current.id }
                    if (otherTracks.none { it.body == current.body } && current.body.isNotEmpty()) {
                        releasedUris = listOf(current.body.toUri())
                    }
                    syncTrackQueue = true
                }
                Kind.TODO, Kind.EVENT, Kind.FINANCE -> recordLocalSyncChange(current, deleted = true, now = System.currentTimeMillis())
                Kind.TASK -> {
                    save(audit(current, "删除任务"))
                    recordLocalSyncChange(current, deleted = true, now = System.currentTimeMillis())
                }
                Kind.JOURNAL -> {
                    if (current.tag.startsWith(AUDIO_JOURNAL_TAG_PREFIX)) {
                        deleteAudioTag = current.tag
                    }
                }
                else -> Unit
            }
        }
        dismissed.forEach(reminderScheduler::dismiss)
        if (removedMessageIds.isNotEmpty() && client.isInitialized()) {
            client.value.evictPreservedAssistantMessages(removedMessageIds)
        }
        val app = getApplication<Application>()
        deleteAudioTag?.let { tag ->
            withContext(Dispatchers.IO) { runCatching { audioJournalFile(app, tag)?.delete() } }
        }
        val resolver = app.contentResolver
        releasedUris.forEach { uri -> runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        if (syncTrackQueue) {
            MusicPlayerController.syncQueue(app, data.value?.get(Kind.TRACK).orEmpty())
        }
    }

    fun taskStatus(id: String, next: TaskStatus) = launch {
        store.write(scheduledWorkChanged = true) {
            val task = entry(id)?.takeIf { it.kind == Kind.TASK } ?: return@write
            val previous = TaskStatus.read(task.tag)
            if (next !in taskTransitions(previous)) return@write
            val now = System.currentTimeMillis()
            val updated = task.copy(tag = next.name, updatedAt = now)
            save(updated)
            recordLocalSyncChange(updated, deleted = false, now = now)
            save(audit(updated, "状态变更", "${previous.label} → ${next.label}"))
        }
    }

    fun newSession() = launch {
        mutableChatTarget.value = null
        store.write {
            val item = Entry(Kind.SESSION, "新会话")
            save(item)
            option("active_session", item.id)
        }
    }

    fun revealChatMessage(message: Entry, onReady: () -> Unit) = launch {
        if (data.value?.find(message.parent)?.kind != Kind.SESSION) return@launch
        store.write { option("active_session", message.parent) }
        mutableChatTarget.value = message.id
        onReady()
    }

    fun addChatPhoto(sessionId: String, uri: Uri, name: String) = launch {
        store.write {
            val session = entry(sessionId)?.takeIf { it.kind == Kind.SESSION } ?: Entry(Kind.SESSION, "图片会话")
            save(session.copy(updatedAt = System.currentTimeMillis()))
            save(Entry(Kind.MESSAGE, name.take(150), uri.toString(), "image", parent = session.id))
            option("active_session", session.id)
        }
        mutableChatTarget.value = null
    }

    private data class ProposalOutcome(
        val status: String,
        val notice: String = "",
        val undoItem: ProposalUndoItem? = null,
    )

    fun resolveProposal(proposalId: String, approved: Boolean) = launch {
        val result = resolveSingleProposalInternal(proposalId, approved)
        when (result.status) {
            "accepted" -> {
                animate(WhaleMotion.SUCCESS)
                val msg = result.notice.ifBlank { "已确认并保存" }
                if (result.undoItem != null) notifyUndo(msg, listOf(result.undoItem))
                else notify(msg)
            }
            "declined" -> {
                animate(WhaleMotion.IDLE)
                notify(result.notice.ifBlank { "已拒绝建议" })
            }
            "failed" -> {
                animate(WhaleMotion.ERROR)
                notify(result.notice.ifBlank { "执行失败" })
            }
            "disabled" -> notify(result.notice.ifBlank { "对应助手权限已关闭，未执行。" })
            "stale" -> notify(result.notice.ifBlank { "原记录已变更，请重新发起。" })
        }
    }

    fun resolveProposalsBatch(proposalIds: List<String>, approved: Boolean) = launch {
        if (proposalIds.isEmpty()) return@launch
        var accepted = 0
        var declined = 0
        var skipped = 0
        var firstFailureNotice = ""
        val undoItems = ArrayList<ProposalUndoItem>()
        for (id in proposalIds) {
            val res = resolveSingleProposalInternal(id, approved)
            when (res.status) {
                "accepted" -> {
                    accepted++
                    res.undoItem?.let { undoItems.add(it) }
                }
                "declined" -> declined++
                "failed", "disabled", "stale", "missing" -> {
                    skipped++
                    if (firstFailureNotice.isEmpty() && res.notice.isNotEmpty()) firstFailureNotice = res.notice
                }
            }
        }
        when {
            approved && accepted > 0 && skipped == 0 -> {
                animate(WhaleMotion.SUCCESS)
                notifyUndo("已确认 $accepted 项", undoItems, accepted)
            }
            approved && accepted > 0 -> {
                animate(WhaleMotion.SUCCESS)
                notifyUndo("已确认 $accepted 项，$skipped 项跳过或失败", undoItems, accepted)
            }
            approved -> {
                animate(WhaleMotion.ERROR)
                notify(firstFailureNotice.ifBlank { "没有可确认的项目" })
            }
            declined > 0 -> {
                animate(WhaleMotion.IDLE)
                notify("已拒绝 $declined 项")
            }
        }
    }

    private fun android.database.sqlite.SQLiteDatabase.takeProposalReminders(parentId: String): List<Entry> {
        val args = arrayOf(parentId, Kind.REMINDER.name)
        val filter = "parent = ? AND kind = ?"
        val rows = query("entries", arrayOf("id"), filter, args, null, null, null).use { c ->
            buildList<Entry> { while (c.moveToNext()) add(checkNotNull(entry(c.getString(0)))) }
        }
        if (rows.isNotEmpty()) delete("entries", filter, args)
        return rows
    }

    fun undoProposal(tokenId: String) = launch {
        val token = activeUndoToken?.takeIf { it.id == tokenId } ?: return@launch
        notify(null)
        var validation = ProposalUndoValidation.EXPIRED
        val dismissedReminders = ArrayList<String>()
        store.write(scheduledWorkChanged = true) {
            val currentById = HashMap<String, Entry>()
            val tombstones = HashMap<String, SyncMeta>()
            for (item in token.items) {
                entry(item.entryId)?.let { currentById[item.entryId] = it }
                item.spawnAfter?.let { spawn -> entry(spawn.id)?.let { currentById[spawn.id] = it } }
                if (item.op == ProposalUndoOp.DELETE) {
                    syncMeta(item.entryId)?.let { tombstones[item.entryId] = it }
                    item.reminders.forEach { child -> entry(child.id)?.let { currentById[it.id] = it } }
                }
            }
            validation = validateProposalUndo(token, currentById, android.os.SystemClock.elapsedRealtime(), tombstones)
            val now = System.currentTimeMillis()
            if (validation != ProposalUndoValidation.VALID) return@write
            for (item in token.items.asReversed()) {
                when (item.op) {
                    ProposalUndoOp.CREATE -> {
                        val after = checkNotNull(item.after)
                        delete("entries", "id = ?", arrayOf(after.id))
                        if (after.kind == Kind.MEMORY) {
                            clearMemoryRelations(after)
                        } else {
                            takeProposalReminders(after.id).mapTo(dismissedReminders) { it.id }
                        }
                        recordLocalSyncChange(after, deleted = true, now = now)
                        if (after.kind != Kind.MEMORY) save(audit(after, "已撤销助手写入"))
                    }
                    ProposalUndoOp.UPDATE -> {
                        val before = checkNotNull(item.before)
                        val restored = before.copy(updatedAt = now)
                        save(restored)
                        recordLocalSyncChange(restored, deleted = false, now = now)
                        item.spawnAfter?.let { spawn ->
                            takeProposalReminders(spawn.id).mapTo(dismissedReminders) { it.id }
                            delete("entries", "id = ?", arrayOf(spawn.id))
                            recordLocalSyncChange(spawn, deleted = true, now = now)
                        }
                        save(audit(before, "已撤销助手修改"))
                    }
                    ProposalUndoOp.DELETE -> {
                        val before = checkNotNull(item.before)
                        val restored = before.copy(updatedAt = now)
                        save(restored)
                        item.reminders.forEach { save(it) }
                        recordLocalSyncChange(restored, deleted = false, now = now)
                        save(audit(before, "已撤销助手删除"))
                    }
                }
                entry(item.proposalId)?.takeIf { it.tag == "accepted" }?.let {
                    save(it.copy(tag = "undone", updatedAt = now))
                }
            }
        }
        dismissedReminders.forEach(reminderScheduler::dismiss)
        when (validation) {
            ProposalUndoValidation.VALID -> {
                animate(WhaleMotion.IDLE)
                notify(token.resultMessage())
            }
            ProposalUndoValidation.EXPIRED -> notify("已超过 30 秒撤销时限")
            ProposalUndoValidation.CONCURRENT_MODIFIED -> notify("记录已被修改，无法撤销")
            ProposalUndoValidation.FORBIDDEN_MEMORY_DELETE -> notify("已删除的私人记忆不支持撤销")
        }
    }

    private suspend fun resolveSingleProposalInternal(proposalId: String, approved: Boolean): ProposalOutcome {
        val previewDraft = data.value?.find(proposalId)?.takeIf { it.kind == Kind.PROPOSAL && it.tag == "pending" }
            ?: return ProposalOutcome("missing")
        if (previewDraft.day == DEVICE_PROPOSAL_DAY) {
            return resolveDeviceProposal(proposalId, approved)
        }
        var outcome = ""
        var handoffToDevice = false
        var dismissedReminders = emptyList<String>()
        var deletedWork = false
        var revokedSharedMemory = false
        var undoItem: ProposalUndoItem? = null
        store.write(scheduledWorkChanged = true) {
            val draft = entry(proposalId)?.takeIf { it.kind == Kind.PROPOSAL && it.tag == "pending" } ?: return@write
            if (draft.day == DEVICE_PROPOSAL_DAY) {
                handoffToDevice = true
                return@write
            }
            val proposal = draft.readAgentProposal() ?: return@write
            if (approved && !proposal.scope.allows(readOption(proposal.scope.option))) {
                outcome = "disabled"
                return@write
            }
            val now = System.currentTimeMillis()
            if (approved) {
                when {
                    proposal.kind == Kind.AUTOMATION && proposal.delete -> {
                        val current = entry(proposal.targetId)
                        val rule = current?.let(AutomationRule::from)
                        if (current == null || rule == null || !rule.matchesAutomationProposal(proposal)) {
                            save(draft.copy(tag = "stale", updatedAt = now))
                            outcome = "stale"
                            return@write
                        }
                        delete("entries", "id = ?", arrayOf(proposal.targetId))
                        undoItem = ProposalUndoItem(current.kind, current.id, ProposalUndoOp.DELETE, current, null, null, draft.id)
                        deletedWork = true
                    }
                    proposal.delete -> {
                        val current = entry(proposal.targetId)
                        if (current == null || current.kind != proposal.kind || current.updatedAt != proposal.targetUpdatedAt ||
                            current.title != proposal.title
                        ) {
                            save(draft.copy(tag = "stale", updatedAt = now))
                            outcome = "stale"
                            return@write
                        }
                        if (current.kind == Kind.MEMORY) {
                            delete("entries", "id = ?", arrayOf(current.id))
                            if (current.flag) {
                                bumpMemoryShareRevision()
                                revokedSharedMemory = true
                            }
                            clearMemoryRelations(current)
                            recordLocalSyncChange(current, deleted = true, now = now)
                        } else {
                            val reminders = takeProposalReminders(current.id)
                            dismissedReminders = reminders.map { it.id }
                            delete("entries", "id = ?", arrayOf(current.id))
                            recordLocalSyncChange(current, deleted = true, now = now)
                            undoItem = ProposalUndoItem(
                                current.kind, current.id, ProposalUndoOp.DELETE, current, null, null, draft.id,
                                tombstone = syncMeta(current.id), reminders = reminders,
                            )
                        }
                        if (current.kind != Kind.MEMORY) save(audit(current, proposal.approvalTitle, "来源：鲸鱼娘会话"))
                        deletedWork = true
                    }
                    proposal.complete != null && proposal.kind == Kind.AUTOMATION -> {
                        val current = entry(proposal.targetId)
                        if (current == null || current.kind != Kind.AUTOMATION || current.updatedAt != proposal.targetUpdatedAt ||
                            current.title != proposal.title || current.flag == proposal.complete || AutomationRule.from(current) == null
                        ) {
                            save(draft.copy(tag = "stale", updatedAt = now))
                            outcome = "stale"
                            return@write
                        }
                        val target = current.copy(flag = proposal.complete, updatedAt = now).withAutomationActivation(current, now)
                        save(target)
                        undoItem = ProposalUndoItem(target.kind, target.id, ProposalUndoOp.UPDATE, current, target, null, draft.id)
                        save(audit(target, proposal.approvalTitle, "来源：鲸鱼娘会话"))
                    }
                    proposal.complete != null -> {
                        val current = entry(proposal.targetId)
                        if (current == null || current.kind != Kind.TODO || current.updatedAt != proposal.targetUpdatedAt ||
                            current.title != proposal.title || current.day != proposal.date || current.flag == proposal.complete
                        ) {
                            save(draft.copy(tag = "stale", updatedAt = now))
                            outcome = "stale"
                            return@write
                        }
                        val target = current.copy(flag = proposal.complete, updatedAt = now)
                        save(target)
                        val spawned = saveNextTodoOccurrence(current, target)
                        undoItem = ProposalUndoItem(target.kind, target.id, ProposalUndoOp.UPDATE, current, target, spawned, draft.id)
                        recordLocalSyncChange(target, deleted = false, now = now)
                        save(audit(target, proposal.approvalTitle, "来源：鲸鱼娘会话"))
                    }
                    else -> {
                        val target = when (proposal.kind) {
                            Kind.MEMORY -> {
                                val type = MemoryType.entries.firstOrNull { it.name == proposal.category } ?: MemoryType.PROFILE
                                Entry(Kind.MEMORY, proposal.title, proposal.body, type.name, parent = draft.id, createdAt = now)
                            }
                            Kind.EVENT -> {
                                val timed = proposal.clock.isNotEmpty()
                                val meta = EventMeta(
                                    endTime = proposal.endTime.ifEmpty { if (timed) defaultEndTimeForStart(proposal.clock) else "" },
                                    location = proposal.location,
                                    timeMode = if (timed) EventTimeMode.TIMED else EventTimeMode.ALL_DAY,
                                )
                                Entry(Kind.EVENT, proposal.title, proposal.body, tag = proposal.clock, day = proposal.date,
                                    parent = meta.encode(), flag = !timed, createdAt = now)
                            }
                            Kind.TODO -> {
                                val pPriority = TodoPriority.entries.firstOrNull { it.name == proposal.priority } ?: TodoPriority.NORMAL
                                val pRepeat = TodoRepeat.entries.firstOrNull { it.name == proposal.repeat } ?: TodoRepeat.NONE
                                val details = TodoDetails(
                                    priority = pPriority,
                                    dueTime = proposal.clock,
                                    endTime = proposal.endTime,
                                    location = proposal.location,
                                    repeat = pRepeat,
                                )
                                Entry(
                                    Kind.TODO,
                                    proposal.title,
                                    proposal.body,
                                    tag = details.encode(),
                                    day = proposal.date,
                                    parent = draft.id,
                                    reminder = proposal.reminder,
                                    createdAt = now,
                                ).withReminderTimestamp(null, now)
                            }
                            Kind.TASK -> Entry(Kind.TASK, proposal.title, proposal.body, tag = TaskStatus.OPEN.name,
                                day = proposal.date, parent = draft.id, createdAt = now)
                            Kind.AUTOMATION -> {
                                val automation = automationEntryFromProposal(proposal, now)
                                if (automation == null) {
                                    save(draft.copy(tag = "failed", updatedAt = now))
                                    outcome = "failed"
                                    return@write
                                }
                                automation
                            }
                            else -> return@write
                        }
                        save(target)
                        undoItem = ProposalUndoItem(target.kind, target.id, ProposalUndoOp.CREATE, null, target, null, draft.id)
                        recordLocalSyncChange(target, deleted = false, now = now)
                        save(audit(target, proposal.approvalTitle, "来源：鲸鱼娘会话"))
                    }
                }
            }
            outcome = if (approved) "accepted" else "declined"
            val resolvedDraft = if (approved && proposal.kind == Kind.MEMORY && proposal.delete) {
                draft.copy(title = "私人记忆", body = proposal.copy(title = "私人记忆", body = "", category = "").encodeForApproval())
            } else draft
            save(resolvedDraft.copy(tag = outcome, updatedAt = now))
            if (proposal.kind != Kind.MEMORY) save(audit(draft, if (approved) "已接受执行建议" else "已拒绝执行建议"))
        }
        dismissedReminders.forEach(reminderScheduler::dismiss)
        if (revokedSharedMemory) cancelActiveSend()
        if (handoffToDevice) return resolveDeviceProposal(proposalId, approved)
        val notice = when {
            outcome == "accepted" && deletedWork -> "已确认并删除"
            outcome == "accepted" -> "已确认并保存"
            outcome == "declined" -> "已拒绝建议"
            outcome == "disabled" -> "对应助手权限已关闭，未执行。"
            else -> ""
        }
        return ProposalOutcome(outcome, notice, undoItem)
    }

    private suspend fun resolveDeviceProposal(proposalId: String, approved: Boolean): ProposalOutcome {
        val draft = data.value?.find(proposalId)?.takeIf { it.kind == Kind.PROPOSAL && it.tag == "pending" }
            ?: return ProposalOutcome("missing")
        val dp = draft.readDeviceProposal() ?: return ProposalOutcome("missing")
        val now = System.currentTimeMillis()
        if (!approved) {
            store.write {
                val cur = entry(proposalId)?.takeIf { it.tag == "pending" } ?: return@write
                save(cur.copy(tag = "declined", updatedAt = now))
                save(audit(cur, "已拒绝设备操作", dp.title))
            }
            return ProposalOutcome("declined", "已拒绝建议")
        }

        val app = getApplication<Application>()
        val snap = data.value ?: return ProposalOutcome("missing")
        if (!snap.allowsAgent(dp.scope)) {
            store.write {
                val cur = entry(proposalId)?.takeIf { it.tag == "pending" } ?: return@write
                save(cur.copy(tag = "disabled", updatedAt = now))
            }
            return ProposalOutcome("disabled", "对应助手权限已关闭，未执行。")
        }

        val permError: String? = when (dp.action) {
            "contact_insert" -> app.requireDevicePermission(PERM_KEY_CONTACTS_WRITE, "写入联系人", DeviceContactsAccess.grantedWrite(app), snap)
            "calendar_insert" -> app.requireDevicePermission(PERM_KEY_CALENDAR_WRITE, "写入系统日历", SystemCalendarWriter.granted(app), snap)
            "alarm_set", "timer_set" -> {
                if (!SystemClockActions.isAvailable(app)) "未找到可用的系统时钟应用"
                else app.requireDevicePermission(PERM_KEY_SET_ALARM, "系统时钟闹钟与计时器", true, snap)
            }
            "dnd_set" -> app.requireDevicePermission(PERM_KEY_DND_POLICY, "系统勿扰模式控制", DndAccess.granted(app), snap)
            "notifications_clear" -> app.requireDevicePermission(PERM_KEY_NOTIFICATION_LISTENER, "通知监听与媒体控制", NotificationListenerAccess.granted(app), snap)
            "social_reply" -> app.requireDevicePermission(PERM_KEY_NOTIFICATION_LISTENER, "通知监听与媒体控制", NotificationListenerAccess.granted(app), snap)
            "social_share" -> null
            else -> "不支持的设备操作"
        }
        if (permError != null) {
            store.write {
                val cur = entry(proposalId)?.takeIf { it.tag == "pending" } ?: return@write
                save(cur.copy(tag = "disabled", updatedAt = now))
            }
            return ProposalOutcome("disabled", permError)
        }

        // 先在存储事务内独占这张卡，再调用系统。单次与批量确认、多个窗口共用同一状态。
        var claimed: Entry? = null
        var disabled = false
        store.write {
            val next = entry(proposalId)?.claimDeviceProposal(draft, now) ?: return@write
            val devicePermission = when (dp.action) {
                "contact_insert" -> PERM_KEY_CONTACTS_WRITE
                "calendar_insert" -> PERM_KEY_CALENDAR_WRITE
                "alarm_set", "timer_set" -> PERM_KEY_SET_ALARM
                "dnd_set" -> PERM_KEY_DND_POLICY
                "notifications_clear", "social_reply" -> PERM_KEY_NOTIFICATION_LISTENER
                else -> null
            }
            disabled = !dp.scope.allows(readOption(dp.scope.option)) ||
                (devicePermission != null && readOption(APP_PERMISSION_DISABLED_PREFIX + devicePermission) == "off") ||
                (dp.action == "social_reply" && !AgentScope.SOCIAL_READ.allows(readOption(AgentScope.SOCIAL_READ.option)))
            if (disabled) save(next.copy(tag = "disabled"))
            else {
                save(next)
                claimed = next
            }
        }
        if (disabled) return ProposalOutcome("disabled", "对应助手权限已关闭，未执行。")
        val executing = claimed ?: return ProposalOutcome("missing")
        val execResult: Result<String> = when (dp.action) {
            "contact_insert" -> withContext(Dispatchers.IO) {
                DeviceContactsAccess.insert(
                    context = app,
                    name = dp.args["name"].orEmpty(),
                    phone = dp.args["phone"].orEmpty(),
                    snapshot = snap,
                ).map { "已保存联系人「${dp.args["name"].orEmpty()}」" }
            }
            "calendar_insert" -> withContext(Dispatchers.IO) {
                val cals = SystemCalendarWriter.writableCalendars(app, snap).getOrElse { return@withContext Result.failure(it) }
                val cal = cals.firstOrNull() ?: return@withContext Result.failure(IllegalStateException("没有可写入的系统日历账户"))
                val startMillis = dp.args["startMillis"]?.toLongOrNull() ?: return@withContext Result.failure(IllegalArgumentException("日期时间无效"))
                val endMillis = dp.args["endMillis"]?.toLongOrNull() ?: (startMillis + 3_600_000L)
                val allDay = dp.args["allDay"] == "true"
                val remMin = dp.args["reminderMinutes"]?.toIntOrNull()
                SystemCalendarWriter.insertEvent(
                    context = app,
                    calendarId = cal.id,
                    title = dp.args["title"].orEmpty(),
                    description = dp.args["description"].orEmpty(),
                    location = dp.args["location"].orEmpty(),
                    startMillis = startMillis,
                    endMillis = endMillis,
                    allDay = allDay,
                    reminderMinutes = remMin,
                    snapshot = snap,
                ).map { eid ->
                    cachedSystemCalendarState = null
                    "已写入系统日历「${cal.displayName}」（eventId=$eid）"
                }
            }
            "alarm_set" -> withContext(Dispatchers.Main.immediate) {
                val h = dp.args["hour"]?.toIntOrNull() ?: -1
                val m = dp.args["minute"]?.toIntOrNull() ?: -1
                SystemClockActions.setAlarm(app, h, m, dp.args["message"].orEmpty(), snap)
                    .map { "已调起系统时钟设置 ${dp.args["time"].orEmpty()} 闹钟" }
            }
            "timer_set" -> withContext(Dispatchers.Main.immediate) {
                val sec = dp.args["seconds"]?.toIntOrNull() ?: 0
                SystemClockActions.setTimer(app, sec, dp.args["message"].orEmpty(), snap)
                    .map { "已调起系统时钟设置 ${dp.args["durationLabel"].orEmpty()} 倒计时" }
            }
            "dnd_set" -> withContext(Dispatchers.Main.immediate) {
                val on = dp.args["on"] == "true"
                DndAccess.setDnd(app, on, snap)
                    .map { if (on) "已开启系统勿扰模式" else "已关闭系统勿扰模式" }
            }
            "notifications_clear" -> withContext(Dispatchers.IO) {
                NotificationListenerAccess.clearAll(app, snap)
                    .map { "已清除全部可清除通知" }
            }
            "social_reply" -> withContext(Dispatchers.IO) { SocialActions.reply(app, dp.args) }
            "social_share" -> withContext(Dispatchers.Main.immediate) { SocialActions.share(app, dp.args) }
            else -> Result.failure(IllegalArgumentException("未知设备操作"))
        }

        val doneNow = System.currentTimeMillis()
        val msg = execResult.getOrNull() ?: (execResult.exceptionOrNull()?.message ?: "执行失败")
        val nextTag = when {
            execResult.isSuccess -> "accepted"
            execResult.exceptionOrNull() is SocialReplyExpired -> "stale"
            else -> "failed"
        }
        store.write {
            val cur = entry(proposalId)?.takeIf { it == executing } ?: return@write
            save(cur.copy(tag = nextTag, updatedAt = doneNow))
            save(audit(cur, if (execResult.isSuccess) dp.approvalTitle else "设备操作执行失败", msg))
        }
        return ProposalOutcome(nextTag, msg)
    }

    fun send(text: String, sessionId: String? = null, attachment: String = "") {
        sendWithAttachments(text = text, sessionId = sessionId, attachment = attachment)
    }

    fun sendWithAttachments(
        text: String,
        sessionId: String? = null,
        attachment: String = "",
        draftImage: DraftImage? = null,
        draftAttachments: List<DraftAttachment> = emptyList(),
        uploadImageToRemote: Boolean = false,
        expectedModel: ModelProfile? = null,
        fromComposer: Boolean = false,
        onAccepted: () -> Unit = {},
    ) {
        val rawInput = text.trim().take(CHAT_MULTI_TEXT_MAX_CHARS)
        val mergedAttachments = when {
            draftAttachments.isNotEmpty() -> draftAttachments
            draftImage != null -> listOf(
                DraftAttachment(draftImage.uri, draftImage.name, "image/*", draftImage.sizeBytes, ChatAttachmentKind.IMAGE),
            )
            else -> emptyList()
        }
        val mediaItems = mergedAttachments.filter {
            it.kind == ChatAttachmentKind.IMAGE || it.kind == ChatAttachmentKind.VIDEO || !it.isReadableTextFile
        }
        val imageItems = mediaItems.filter { it.kind == ChatAttachmentKind.IMAGE }
        val snapshot = data.value ?: return
        if ((rawInput.isEmpty() && mediaItems.isEmpty()) || mutableSending.value) return
        val current = snapshot.find(sessionId ?: snapshot.option("active_session"))?.takeIf { it.kind == Kind.SESSION }
        val report = current?.let { snapshot.pinnedBrief(it.id) }
        val activeProfile = snapshot.activeModelProfile()
        if (fromComposer && expectedModel != activeProfile) {
            notify("对话模型已变更，请先核对发送范围。草稿已保留。")
            return
        }
        val canUploadImage = imageItems.isNotEmpty() && uploadImageToRemote && report == null && activeProfile != null
        val defaultPrompt = if (imageItems.size > 1) "请帮我看看这些图片。" else "请帮我看看这张图片。"
        val input = if (rawInput.isEmpty() && canUploadImage) defaultPrompt else rawInput
        val local = if (canUploadImage) null else localReplyWithBrief(input, snapshot, LocalDate.now(), report)
        val remote = input.isNotEmpty() && local == null && activeProfile != null
        val app = getApplication<Application>()
        if (remote && !isNetworkConnected(app)) {
            notify("当前设备离线，无法连接远程模型「${activeProfile.name}」。可保留草稿或切回本机模式。")
            return
        }

        mutableChatTarget.value = null
        mutableSending.value = true
        lateinit var job: Job
        job = launch {
            val resolver = app.contentResolver
            val newGrants = mutableListOf<Uri>()
            var committed = false
            try {
                val uploadTargets = if (remote && canUploadImage) {
                    imageItems.take(CHAT_MAX_REMOTE_IMAGES).map { it.uri }.toSet()
                } else emptySet()
                val byteBudget = remoteImageByteBudget(uploadTargets.size.coerceAtLeast(1))
                val prepResult = if (mediaItems.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val dataUrls = mutableListOf<String>()
                            mediaItems.forEach { item ->
                                val uri = item.uri.toUri()
                                when (item.kind) {
                                    ChatAttachmentKind.IMAGE -> {
                                        if (item.uri in uploadTargets) {
                                            dataUrls += encodeImageToDataUrl(resolver, uri, byteBudget)
                                        } else {
                                            decodeChatImage(resolver, uri, 160).recycle()
                                        }
                                    }
                                    ChatAttachmentKind.VIDEO -> {
                                        resolver.openFileDescriptor(uri, "r")?.use { }
                                            ?: error("无法读取所选视频，请重新选择。")
                                    }
                                    ChatAttachmentKind.FILE -> {
                                        resolver.openInputStream(uri)?.use { stream ->
                                            stream.read(ByteArray(1))
                                        } ?: error("无法读取所选文件，请重新选择。")
                                    }
                                }
                                if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) {
                                    runCatching {
                                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        newGrants += uri
                                    }
                                }
                            }
                            dataUrls.toList()
                        }
                    }
                } else Result.success(emptyList())

                val imageDataUrls = prepResult.getOrElse {
                    notify("无法读取或保留所选附件，请重新选择有效文件。草稿已保留。")
                    return@launch
                }

                val now = System.currentTimeMillis()
                val title = input.take(26).ifBlank {
                    mediaItems.firstOrNull()?.name?.take(26).orEmpty().ifBlank { "多附件会话" }
                }
                val session = current?.let { if (it.title == "新会话") it.copy(title = title) else it }
                    ?: Entry(Kind.SESSION, title)
                val mediaEntries = mediaItems.mapIndexed { idx, item ->
                    val ts = now + idx
                    when (item.kind) {
                        ChatAttachmentKind.IMAGE -> Entry(
                            Kind.MESSAGE,
                            item.name.take(150),
                            item.uri,
                            "image",
                            parent = session.id,
                            createdAt = ts,
                            updatedAt = ts,
                            flag = item.uri in uploadTargets,
                        )
                        ChatAttachmentKind.VIDEO -> Entry(
                            Kind.MESSAGE,
                            item.name.take(150),
                            item.uri,
                            "video",
                            day = encodeChatMediaMeta(item.mimeType, item.sizeBytes, item.durationMs),
                            parent = session.id,
                            createdAt = ts,
                            updatedAt = ts,
                        )
                        ChatAttachmentKind.FILE -> Entry(
                            Kind.MESSAGE,
                            item.name.take(150),
                            item.uri,
                            "file",
                            day = encodeChatMediaMeta(item.mimeType, item.sizeBytes),
                            parent = session.id,
                            createdAt = ts,
                            updatedAt = ts,
                        )
                    }
                }
                val uploadedPhotoEntries = mediaEntries.filter { it.tag == "image" && it.flag }
                val turn = Entry(
                    Kind.MESSAGE,
                    "",
                    input,
                    if (remote) "user_remote" else "user",
                    day = attachment.take(160),
                    parent = session.id,
                    flag = input == "吃白饭",
                    createdAt = now + mediaEntries.size,
                    updatedAt = now + mediaEntries.size,
                )
                store.write {
                    val stored = entry(session.id)
                    if (current != null && stored == null) return@write
                    val latest = data.value
                    if (remote && (latest == null || latest.activeModelProfile() != activeProfile ||
                            latest.pinnedBrief(session.id) != null || !snapshot.sameRemoteScope(latest, session.id))
                    ) {
                        return@write
                    }
                    save((stored ?: session).copy(title = session.title, updatedAt = now))
                    mediaEntries.forEach { save(it) }
                    if (input.isNotEmpty()) save(turn)
                    option("active_session", session.id)
                    if (fromComposer) clearChatDraft(sessionId ?: current?.id.orEmpty())
                    committed = true
                }
                if (!committed) {
                    notify("会话或模型配置已变更。请核对发送范围，草稿已保留。")
                    return@launch
                }
                onAccepted()
                when {
                    input.isEmpty() -> notify(
                        if (mediaEntries.size > 1) "已保存 ${mediaEntries.size} 个附件到本机会话"
                        else "附件已保存到本机会话",
                    )
                    local != null -> saveLocalReply(local, session, turn)
                    !remote -> saveLocalReply(
                        LocalReply(
                            "我现在在本机离线模式，能帮你查今日或晚间简报、记带提醒或重复的待办、查空闲时段、管理私人记忆与设备工具。点右上角「助手能力」可看完整清单；想自由对话，去「模型管理」选一个模型就行。",
                        ),
                        session,
                        turn,
                    )
                    else -> sendToModel(snapshot, session, turn, imageDataUrls, uploadedPhotoEntries)
                }
            } finally {
                if (!committed && newGrants.isNotEmpty()) {
                    newGrants.forEach { uri ->
                        runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    }
                }
                if (activeSendJob === job) {
                    activeSendJob = null
                    mutableSending.value = false
                }
            }
        }
        activeSendJob = job
    }

    /** 取消当前进行中的消息回复，供「撤回并修改」立即进入编辑态。 */
    fun cancelActiveSend() {
        val current = activeSendJob
        activeSendJob = null
        current?.cancel()
        mutableSending.value = false
        if (mutableMotion.value == WhaleMotion.THINK) animate(WhaleMotion.IDLE)
    }

    /**
     * 修改会话中已发送的任意用户消息（无论是语音还是手动输入），
     * 保留编辑前记录快照（对齐桌面端 ReplacedTurns），并清理后续旧轮次重新生成回复。
     */
    fun editAndRerunMessage(
        sessionId: String,
        messageId: String,
        newText: String,
        onDone: (Boolean) -> Unit = {},
    ) {
        val cleanText = newText.trim().take(CHAT_MULTI_TEXT_MAX_CHARS)
        val snapshot = data.value
        if (snapshot == null || cleanText.isEmpty() || mutableSending.value) {
            onDone(false)
            return
        }
        val session = snapshot.find(sessionId)?.takeIf { it.kind == Kind.SESSION }
        val sessionMessages = snapshot[Kind.MESSAGE].filter { it.parent == sessionId }.asReversed()
        val targetIndex = sessionMessages.indexOfFirst { it.id == messageId && it.tag in setOf("user", "user_remote") }
        if (session == null || targetIndex < 0) {
            notify("原消息已不可用。")
            onDone(false)
            return
        }
        val target = sessionMessages[targetIndex]
        val report = snapshot.pinnedBrief(session.id)
        val activeProfile = snapshot.activeModelProfile()
        val local = localReplyWithBrief(cleanText, snapshot, LocalDate.now(), report)
        val remote = local == null && activeProfile != null
        val app = getApplication<Application>()
        if (remote && !isNetworkConnected(app)) {
            notify("当前设备离线，无法连接远程模型「${activeProfile.name}」。请保留编辑或切回本机模式。")
            onDone(false)
            return
        }

        mutableChatTarget.value = null
        mutableSending.value = true
        lateinit var job: Job
        job = launch {
            var committed = false
            val now = System.currentTimeMillis()
            val updatedTurn = target.copy(
                title = "",
                body = cleanText,
                tag = if (remote) "user_remote" else "user",
                flag = cleanText == "吃白饭",
                updatedAt = now,
            )
            val nextSessionTitle = if (targetIndex == 0 && session.title == target.body.take(26)) {
                cleanText.take(26).ifBlank { session.title }
            } else session.title
            val updatedSession = session.copy(title = nextSessionTitle, updatedAt = now)
            try {
                store.write {
                    val storedSession = entry(session.id) ?: return@write
                    val storedTarget = entry(target.id) ?: return@write
                    val latest = data.value
                    if (remote && (latest == null || latest.activeModelProfile() != activeProfile ||
                            latest.pinnedBrief(session.id) != null || !snapshot.sameRemoteScope(latest, session.id))
                    ) {
                        return@write
                    }
                    val tailMessages = sessionMessages.subList(targetIndex, sessionMessages.size)
                    val previousTurns = latest?.replacedChatTurns(session.id).orEmpty()
                    val archived = ReplacedChatTurn(at = now, messages = tailMessages.map { it.toReplacedChatMessage() })
                    val encodedReplaced = encodeReplacedChatTurns(previousTurns + archived)
                    if (encodedReplaced.isNotEmpty()) option(chatReplacedOptionKey(session.id), encodedReplaced)

                    val removedFollowing = sessionMessages.subList(targetIndex + 1, sessionMessages.size)
                    removedFollowing.forEach { old ->
                        delete("entries", "id = ?", arrayOf(old.id))
                    }
                    if (client.isInitialized()) {
                        client.value.evictPreservedAssistantMessages(tailMessages.map { it.id })
                    }
                    removeChatProposals(session.id, tailMessages.mapTo(hashSetOf()) { it.id })
                    save(updatedTurn)
                    save(storedSession.copy(title = nextSessionTitle, updatedAt = now))
                    committed = true
                }
                if (!committed) {
                    notify("会话或模型配置已变更，修改未保存。")
                    onDone(false)
                    return@launch
                }
                onDone(true)
                val latestSnapshot = data.value ?: snapshot
                when {
                    local != null -> saveLocalReply(local, updatedSession, updatedTurn)
                    !remote -> saveLocalReply(
                        LocalReply(
                            "我现在在本机离线模式，能帮你查今日或晚间简报、记带提醒或重复的待办、查空闲时段、管理私人记忆与设备工具。点右上角「助手能力」可看完整清单；想自由对话，去「模型管理」选一个模型就行。",
                        ),
                        updatedSession,
                        updatedTurn,
                    )
                    else -> sendToModel(latestSnapshot, updatedSession, updatedTurn, imageDataUrls = emptyList(), uploadedPhotos = emptyList())
                }
            } finally {
                if (activeSendJob === job) {
                    activeSendJob = null
                    mutableSending.value = false
                }
            }
        }
        activeSendJob = job
    }

    fun saveArtifactToJournal(artifact: ChatArtifact, onDone: (Boolean) -> Unit) = launch {
        var saved = false
        try {
            val journal = artifact.toJournal(LocalDate.now(), System.currentTimeMillis())
            store.write { save(journal) }
            saved = true
            notify("已另存为本机日记")
        } finally {
            onDone(saved)
        }
    }

    fun beginArtifactExport(messageId: String, format: ArtifactExportFormat): String? {
        if (ArtifactExportFormat.entries.any { savedState.get<String>(it.exportStateKey) != null }) {
            notify("请先完成或取消当前导出。")
            return null
        }
        val artifact = data.value?.chatArtifact(messageId)
        if (artifact == null) {
            notify("原消息已不可用。")
            return null
        }
        savedState[format.exportStateKey] = messageId
        return format.fileName(artifact)
    }

    fun artifactPickerUnavailable(format: ArtifactExportFormat) {
        savedState.remove<String>(format.exportStateKey)
        notify("无法打开文件保存位置，请重试。")
    }

    fun completeArtifactExport(format: ArtifactExportFormat, uri: Uri?) {
        val messageId = savedState.remove<String>(format.exportStateKey)
        if (uri == null) return
        if (messageId == null) {
            notify("未找到待导出的消息，请从原会话重新导出。")
            return
        }
        launch {
            if (data.value == null) store.load()
            val artifact = data.value?.chatArtifact(messageId)
            if (artifact == null) {
                notify("原消息已不可用，未写入文件。")
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(getApplication<Application>().contentResolver.openOutputStream(uri, "wt"))
                        .bufferedWriter(Charsets.UTF_8)
                        .use { it.write(format.content(artifact)) }
                }
            }
            result.onSuccess { notify("已导出 ${format.label}") }
                .onFailure { notify("导出失败，请重试或换一个保存位置。") }
        }
    }

    private suspend fun resolveAgentLocationReply(): String {
        val snap = data.value ?: return "暂无法读取当前配置。"
        if (!snap.allowsAgent(AgentScope.LOCATION_READ)) return AgentScope.LOCATION_READ.deniedReply().text
        val precision = snap.locationPrecisionMode()
        if (precision == LocationPrecisionMode.OFF) {
            return "设备定位已在应用内关闭。可在「我的 → 应用权限」或「日程天气与位置」中开启大致或精确位置。"
        }
        val app = getApplication<Application>()
        if (!app.hasCoarseLocationPermission()) {
            return "尚未授予系统位置权限。请前往「我的 → 应用权限」授予位置权限后再试。"
        }
        val preferPrecise = precision == LocationPrecisionMode.PRECISE
        val res = resolveDeviceLocationCity(app, preferPrecise = preferPrecise)
        val city = res.getOrNull()
        if (city != null) {
            store.write { option(DEVICE_LOCATION_LAST_OPTION, city.encode()) }
            val coords = String.format(Locale.ROOT, if (city.isPrecise) "%.4f, %.4f" else "%.2f, %.2f", city.lat, city.lon)
            val modeText = if (city.isPrecise) "精确位置" else "大致位置"
            return "当前位置：${city.fullLocationSummary()}（$modeText，$coords）。"
        }
        val cached = snap.lastKnownLocationRecord(app.hasFineLocationPermission())
        if (cached != null) {
            val whenText = if (cached.updatedAt > 0L) {
                Instant.ofEpochMilli(cached.updatedAt).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT))
            } else "此前记录"
            return "暂时未能刷新实时定位，上次已知位置（$whenText）：${cached.fullLocationSummary()}。"
        }
        return res.exceptionOrNull()?.message ?: "暂时无法获取当前位置，请检查系统定位服务或改用手动选城市。"
    }

    private suspend fun buildRemoteDeviceContext(
        snapshot: Snapshot, userText: String, topics: Set<AgentScope>,
    ): String = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val parts = mutableListOf<String>()
        if (AgentScope.LOCATION_READ in topics && snapshot.allowsAgentRemote(AgentScope.LOCATION_READ) &&
            snapshot.locationPrecisionMode() != LocationPrecisionMode.OFF &&
            app.hasCoarseLocationPermission()
        ) {
            val last = snapshot.lastKnownLocationRecord(app.hasFineLocationPermission())
            if (last != null) {
                val modeText = if (last.isPrecise) "精确" else "大致"
                parts += "最近已知设备位置（$modeText）：${last.fullLocationSummary()}"
            }
        }
        if (AgentScope.CONTACTS_READ in topics && snapshot.allowsAgentRemote(AgentScope.CONTACTS_READ)) {
            DeviceContactsAccess.search(app, "", limit = 100, snapshot = snapshot).getOrNull()?.let { contacts ->
                val hits = contacts.filter { c -> c.name.isNotBlank() && userText.contains(c.name, ignoreCase = true) }.take(5)
                if (hits.isNotEmpty()) {
                    parts += "相关联系人：" + hits.joinToString("；") { c ->
                        "${c.name}(${c.phones.firstOrNull().orEmpty().ifBlank { "无号码" }})"
                    }
                }
            }
        }
        if (AgentScope.SMS_READ in topics && snapshot.allowsAgentRemote(AgentScope.SMS_READ)) {
            DeviceSmsAccess.read(app, SmsBox.ALL, "", limit = 5, snapshot = snapshot).getOrNull()?.takeIf { it.isNotEmpty() }?.let { list ->
                parts += "最近短信摘要：\n" + list.joinToString("\n") { s ->
                    "- ${s.address}：${snippet(maskVerificationCodes(s.body), 60)}"
                }
            }
        }
        if (AgentScope.CALL_LOG_READ in topics && snapshot.allowsAgentRemote(AgentScope.CALL_LOG_READ)) {
            DeviceCallLogAccess.read(app, missedOnly = false, limit = 5, snapshot = snapshot).getOrNull()?.takeIf { it.isNotEmpty() }?.let { list ->
                parts += "最近通话摘要：\n" + list.joinToString("\n") { c ->
                    "- ${c.cachedName.ifBlank { c.number }} · ${callTypeLabel(c.type)} · ${formatCallDuration(c.durationSec)}"
                }
            }
        }
        if (AgentScope.PHONE_STATE_READ in topics && snapshot.allowsAgentRemote(AgentScope.PHONE_STATE_READ)) {
            DevicePhoneStateAccess.read(app, snapshot).getOrNull()?.let { s ->
                parts += "设备电话状态：SIM ${s.simStateLabel}，运营商 ${s.simOperator}，网络 ${s.networkTypeLabel}"
            }
        }
        if (AgentScope.NOTIFICATION_READ in topics &&
            snapshot.allowsAgentRemote(AgentScope.NOTIFICATION_READ) &&
            app.isDevicePermissionEnabled(PERM_KEY_NOTIFICATION_LISTENER, NotificationListenerAccess.granted(app), snapshot)
        ) {
            val list = NotificationStore.notifications.value.take(8)
            if (list.isNotEmpty()) {
                parts += "最近通知标题：\n" + list.joinToString("\n") { n -> "- ${n.appLabel}：${n.title}" }
            }
        }
        if (AgentScope.SOCIAL_READ in topics &&
            snapshot.allowsAgentRemote(AgentScope.SOCIAL_READ) &&
            app.isDevicePermissionEnabled(PERM_KEY_NOTIFICATION_LISTENER, NotificationListenerAccess.granted(app), snapshot)
        ) {
            val conversations = SocialMessageStore.conversations.value.take(5)
            if (conversations.isNotEmpty()) {
                parts += "最近社交会话消息（验证码已脱敏）：\n" + conversations.joinToString("\n") { c ->
                    "- ${c.appLabel} · ${c.title}：" + c.messages.takeLast(2).joinToString("；") { m ->
                        "${m.sender.ifBlank { "对方" }}：${snippet(m.text, 60)}"
                    }
                }
            }
        }
        if (AgentScope.USAGE_READ in topics && snapshot.allowsAgentRemote(AgentScope.USAGE_READ)) {
            UsageStatsAccess.todaySummary(app, days = 1, snapshot = snapshot).getOrNull()?.let { u ->
                val top = u.topApps.take(5).joinToString("、") { "${it.appLabel}(${formatDurationCompact(it.durationMs)})" }
                parts += "今日屏幕时长：${formatDurationCompact(u.totalMs)}" + if (top.isNotEmpty()) "（常用：$top）" else ""
            }
        }
        parts.joinToString("\n")
    }

    private val webSearchClient = WebSearchClient()

    internal fun webSearchEngine(): String = data.value?.option(WEB_SEARCH_ENGINE_OPTION).orEmpty().ifBlank { "auto" }

    internal fun setWebSearchEngine(value: String) = setting(WEB_SEARCH_ENGINE_OPTION, value)

    internal fun webSearchKeys(): WebSearchKeys {
        val options = data.value ?: return WebSearchKeys()
        fun read(key: String): String = runCatching {
            KeyVault.decrypt(options.option(key))
        }.getOrDefault("")
        return WebSearchKeys(
            bocha = read(WEB_SEARCH_KEY_BOCHA),
            tavily = read(WEB_SEARCH_KEY_TAVILY),
            serper = read(WEB_SEARCH_KEY_SERPER),
            kimi = read(WEB_SEARCH_KEY_KIMI),
        )
    }

    internal fun webSearchKeyMasked(provider: String): String {
        val raw = when (provider) {
            "bocha" -> webSearchKeys().bocha
            "tavily" -> webSearchKeys().tavily
            "kimi" -> webSearchKeys().kimi
            else -> webSearchKeys().serper
        }
        return if (raw.isEmpty()) "" else "已保存 · ${raw.take(4)}…${raw.takeLast(4)}"
    }

    internal fun saveWebSearchKey(provider: String, value: String, onDone: (Boolean) -> Unit = {}) = launch {
        val key = when (provider) {
            "bocha" -> WEB_SEARCH_KEY_BOCHA
            "tavily" -> WEB_SEARCH_KEY_TAVILY
            "kimi" -> WEB_SEARCH_KEY_KIMI
            else -> WEB_SEARCH_KEY_SERPER
        }
        val clean = value.trim()
        if (clean.isEmpty()) {
            store.writeOption(key, "")
            onDone(true)
            return@launch
        }
        val encrypted = withContext(Dispatchers.IO) { runCatching { KeyVault.encrypt(clean) }.getOrNull() }
        if (encrypted == null) {
            notify("密钥加密失败，未保存。")
            onDone(false)
            return@launch
        }
        store.writeOption(key, encrypted)
        notify("已加密保存搜索密钥，仅存本机。")
        onDone(true)
    }

    internal fun clearWebSearchKey(provider: String) = launch {
        val key = when (provider) {
            "bocha" -> WEB_SEARCH_KEY_BOCHA
            "tavily" -> WEB_SEARCH_KEY_TAVILY
            "kimi" -> WEB_SEARCH_KEY_KIMI
            else -> WEB_SEARCH_KEY_SERPER
        }
        store.writeOption(key, "")
        notify("已清除该搜索密钥。")
    }

    private suspend fun resolveDeviceQuery(query: DeviceQuery): Pair<String, Boolean> = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val snap = data.value
        fun <T> formatLines(items: List<T>, emptyText: String, mapper: (T) -> String): String =
            if (items.isEmpty()) emptyText
            else items.take(7).joinToString("\n", transform = mapper) +
                if (items.size > 7) "\n共 ${items.size} 项。" else ""

        when (query) {
            is DeviceQuery.Contacts -> {
                DeviceContactsAccess.search(app, query.term, limit = 30, snapshot = snap).fold(
                    onSuccess = { list ->
                        formatLines(list, "通讯录中没有找到与「${query.term}」匹配的联系人。") { c ->
                            val contactInfo = (c.phones + c.emails).joinToString(" · ").ifBlank { "无号码或邮箱" }
                            "${c.name} · $contactInfo"
                        } to false
                    },
                    onFailure = { (it.message ?: "读取联系人失败") to false },
                )
            }
            is DeviceQuery.Sms -> {
                DeviceSmsAccess.read(app, query.box, query.keyword, limit = 30, snapshot = snap).fold(
                    onSuccess = { list ->
                        formatLines(list, "没有符合条件的短信。") { s ->
                            "${s.address}（${smsTypeLabel(s.type)}）· ${snippet(maskVerificationCodes(s.body), 60)}"
                        } to false
                    },
                    onFailure = { (it.message ?: "读取短信失败") to false },
                )
            }
            is DeviceQuery.Calls -> {
                DeviceCallLogAccess.read(app, query.missedOnly, limit = 30, snapshot = snap).fold(
                    onSuccess = { list ->
                        formatLines(list, if (query.missedOnly) "暂无未接来电。" else "暂无通话记录。") { c ->
                            "${c.cachedName.ifBlank { c.number }} · ${callTypeLabel(c.type)} · ${formatCallDuration(c.durationSec)}"
                        } to false
                    },
                    onFailure = { (it.message ?: "读取通话记录失败") to false },
                )
            }
            DeviceQuery.PhoneState -> {
                DevicePhoneStateAccess.read(app, snap).fold(
                    onSuccess = { s ->
                        val dataText = when (s.dataEnabled) {
                            true -> "已开启"
                            false -> "已关闭"
                            null -> "未知"
                        }
                        "SIM 状态：${s.simStateLabel} · SIM 运营商：${s.simOperator}\n网络运营商：${s.networkOperator} · 制式：${s.phoneTypeLabel} / ${s.networkTypeLabel}\n移动数据：$dataText" to false
                    },
                    onFailure = { (it.message ?: "读取设备状态失败") to false },
                )
            }
            DeviceQuery.Notifications -> {
                val err = app.requireDevicePermission(
                    PERM_KEY_NOTIFICATION_LISTENER,
                    "通知监听与媒体控制",
                    NotificationListenerAccess.granted(app),
                    snap,
                )
                if (err != null) return@withContext err to false
                val list = NotificationStore.notifications.value
                formatLines(list, "当前内存中没有捕获的系统通知。") { n ->
                    val body = if (n.text.isNotBlank()) "：${snippet(n.text, 50)}" else ""
                    "${n.appLabel} · ${n.title}$body"
                } to false
            }
            is DeviceQuery.Usage -> {
                UsageStatsAccess.todaySummary(app, query.days, snap).fold(
                    onSuccess = { u ->
                        val header = "${if (query.days == 1) "今日" else "近 ${query.days} 天"}屏幕使用总时长：${formatDurationCompact(u.totalMs)}"
                        val body = if (u.topApps.isEmpty()) {
                            "$header\n暂无前台应用统计。"
                        } else {
                            val lines = u.topApps.take(6).map { a -> "${a.appLabel} · ${formatDurationCompact(a.durationMs)}" }
                            (listOf(header) + lines).joinToString("\n") +
                                if (u.topApps.size > 6) "\n共 ${u.topApps.size} 个应用。" else ""
                        }
                        body to false
                    },
                    onFailure = { (it.message ?: "读取使用统计失败") to false },
                )
            }
            is DeviceQuery.Files -> {
                SharedStorageAccess.search(app, SharedStorageAccess.rootDirectory(), query.term, snapshot = snap).fold(
                    onSuccess = { list ->
                        formatLines(list, "没有找到名称包含「${query.term}」的文件。") { f ->
                            "${if (f.isDirectory) "[目录] " else ""}${f.name}"
                        } to false
                    },
                    onFailure = { (it.message ?: "检索文件失败") to false },
                )
            }
            is DeviceQuery.Media -> {
                NotificationListenerAccess.controlMedia(app, null, query.action, snap).fold(
                    onSuccess = { msg -> msg to true },
                    onFailure = { (it.message ?: "控制媒体失败") to false },
                )
            }
            is DeviceQuery.WebSearch -> {
                webSearchClient.search(query.term, webSearchKeys(), webSearchEngine()).fold(
                    onSuccess = { formatWebSearchReply(it) to false },
                    onFailure = { (it.message ?: "联网搜索失败") to false },
                )
            }
            is DeviceQuery.WebFetch -> {
                webSearchClient.fetch(query.url).fold(
                    onSuccess = { formatWebFetchReply(it) to false },
                    onFailure = { (it.message ?: "网页读取失败") to false },
                )
            }
            is DeviceQuery.Social -> {
                val err = app.requireDevicePermission(
                    PERM_KEY_NOTIFICATION_LISTENER,
                    "通知监听与媒体控制",
                    NotificationListenerAccess.granted(app),
                    snap,
                )
                if (err != null) return@withContext err to false
                val list = SocialMessageStore.conversations.value
                val filtered = if (query.reference.isBlank()) list else socialCandidates(list, query.reference)
                formatSocialSummary(filtered) to false
            }
        }
    }

    private suspend fun saveLocalReply(reply: LocalReply, session: Entry, turn: Entry) {
        val locationResponse = if (reply.queryLocation) resolveAgentLocationReply() else null
        val deviceQueryResponse = reply.deviceQuery?.let { q ->
            val scope = reply.scope
            if (scope == null || data.value?.allowsAgent(scope) == true) resolveDeviceQuery(q)
            else scope.deniedReply().text to false
        }
        val playback = reply.playback
        val playbackResponse = playback?.let {
            if (data.value?.allowsAgent(AgentScope.MUSIC_CONTROL) == true) performAgentPlayback(it)
            else AgentScope.MUSIC_CONTROL.deniedReply().text to false
        }
        var offeredProposal = false
        val proposals = reply.allProposals()
        val deviceProposals = reply.allDeviceProposals()
        store.write {
            if (entry(turn.id) != turn || entry(session.id) == null) return@write
            val scope = reply.scope
            val allowed = scope == null || scope.allows(readOption(scope.option))
            val content = when {
                !allowed -> checkNotNull(scope).deniedReply().text
                locationResponse != null -> locationResponse
                deviceQueryResponse != null -> deviceQueryResponse.first
                playbackResponse != null -> playbackResponse.first
                else -> reply.text
            }
            val message = Entry(Kind.MESSAGE, "", content, "agent", parent = session.id, flag = reply.sticker)
            if (allowed && (reply.deviceQuery is DeviceQuery.Social || reply.deviceQuery == DeviceQuery.Notifications)) {
                NotificationStore.preview(message)
                save(message.withoutNotificationContent())
            } else save(message)
            if (allowed) {
                var idx = 0
                proposals.forEach { draft ->
                    save(
                        Entry(
                            Kind.PROPOSAL,
                            draft.title,
                            draft.encodeForApproval(),
                            "pending",
                            draft.kind.name,
                            session.id,
                            id = proposalIdFor(message.id, idx++),
                        ),
                    )
                    offeredProposal = true
                }
                deviceProposals.forEach { dp ->
                    save(
                        Entry(
                            Kind.PROPOSAL,
                            dp.title,
                            dp.encodeForApproval(),
                            "pending",
                            DEVICE_PROPOSAL_DAY,
                            session.id,
                            id = proposalIdFor(message.id, idx++),
                        ),
                    )
                    offeredProposal = true
                }
            }
            if (playbackResponse?.second == true) save(audit(session, "助手操作播放器", playbackResponse.first))
            if (deviceQueryResponse?.second == true) save(audit(session, "助手控制系统媒体", deviceQueryResponse.first))
        }
        animate(when {
            reply.sticker -> WhaleMotion.RICE
            offeredProposal -> WhaleMotion.WAIT
            turn.body in setOf("你好", "嗨") -> WhaleMotion.WAVE
            else -> WhaleMotion.IDLE
        })
    }

    private fun performAgentPlayback(request: AgentPlaybackRequest): Pair<String, Boolean> {
        val context = getApplication<Application>()
        val current = MusicPlayerController.state.value
        if (request.command == AgentPlaybackCommand.PLAY_LOCAL) {
            val tracks = data.value?.get(Kind.TRACK).orEmpty()
            val exact = tracks.filter { it.title.equals(request.value, ignoreCase = true) }
            val candidates = exact.ifEmpty {
                val query = request.value
                tracks.filter { entry ->
                    entry.title.contains(query, true) || entry.title.plus(" ").plus(entry.tag).contains(query, true)
                }
            }
            val selected = candidates.singleOrNull() ?: return if (candidates.isEmpty()) {
                "本地曲库里没有找到「" + request.value.take(100) + "」。" to false
            } else {
                "匹配到多首歌曲。请用完整歌名或加上歌手：" +
                    candidates.take(4).joinToString("、") { it.title + " · " + it.tag } to false
            }
            val queued = current.queueItems.firstOrNull { it.isLocal && it.trackId == selected.id }
            if (queued != null) MusicPlayerController.playQueueEntry(context, queued.queueEntryId)
            else MusicPlayerController.playTrack(context, selected.id, listOf(selected.id), mapOf(selected.id to selected))
            return "已请求播放「" + selected.title + "」。" to true
        }
        if (current.trackId.isEmpty()) return "时弦播放器里还没有曲目。" to false
        return when (request.command) {
            AgentPlaybackCommand.STATUS -> {
                val state = when {
                    current.error != null -> "播放异常"
                    current.isPreparing -> "正在加载"
                    current.isPlaying -> "正在播放"
                    else -> "已暂停"
                }
                listOf(state, current.title, current.artist).filter(String::isNotBlank).joinToString(" · ") to false
            }
            AgentPlaybackCommand.PAUSE -> {
                if (!current.isPlaying && !current.isPreparing) return "播放器已经暂停。" to false
                MusicPlayerController.togglePlayPause(context)
                "已请求暂停播放。" to true
            }
            AgentPlaybackCommand.RESUME -> {
                if (current.isPlaying || current.isPreparing) return "播放器正在播放或加载。" to false
                MusicPlayerController.togglePlayPause(context)
                "已请求继续播放。" to true
            }
            AgentPlaybackCommand.PREVIOUS, AgentPlaybackCommand.NEXT -> {
                if (current.queueItems.size < 2) return "播放队列只有一首，无法切歌。" to false
                if (request.command == AgentPlaybackCommand.PREVIOUS) MusicPlayerController.prev(context)
                else MusicPlayerController.next(context)
                "已发出切歌指令。" to true
            }
            AgentPlaybackCommand.PLAY_LOCAL -> error("Handled above")
        }
    }


    private suspend fun sendToModel(
        snapshot: Snapshot,
        session: Entry,
        turn: Entry,
        imageDataUrls: List<String>,
        uploadedPhotos: List<Entry>,
    ) {
        animate(WhaleMotion.THINK)
        val replyId = java.util.UUID.randomUUID().toString()
        val profile = snapshot.activeModelProfile()
        val endpoint = profile?.let { endpoint(it) }
        val source = profile?.historySource()
        val latest = data.value
        val canRequest = latest?.activeModelProfile() == profile && latest?.pinnedBrief(session.id) == null
        val today = LocalDate.now()
        val collected = CollectedProposals()
        val toolsUnsupportedPreviously = profile != null &&
            latest?.option(MODEL_NO_TOOLS_OPTION_PREFIX + profile.context) == "1"
        val tools = if (canRequest && !toolsUnsupportedPreviously && latest != null) {
            buildRemoteToolDefinitions(latest).takeIf { it.length() > 0 }
        } else null
        val capabilitiesSummary = latest?.let { buildCapabilitiesSummary(it, today) }.orEmpty()
        // 统一每会话联网开关（默认公共）：hosted 且供应商支持才走服务端，否则如实提示并回退公共。
        val webMode = latest?.let { sessionWebMode(it, session.id) } ?: "public"
        val hostedWebKind = hostedKind(profile)
        val hostedAllowed = latest != null && latest.allowsAgent(AgentScope.WEB_SEARCH) && webMode == "hosted"
        val hostedMode = if (hostedAllowed && hostedSupported(hostedWebKind, profile)) {
            hostedWebModeFor(turn.body, manualSearch = true)
        } else null
        val hostedRequest = hostedMode?.let { HostedWebRequest(checkNotNull(hostedWebKind), it) }
        if (hostedAllowed && hostedRequest == null && hostedWebModeFor(turn.body, manualSearch = true) != null) {
            notify(hostedUnsupportedHint(hostedWebKind, profile))
        }
        val app = getApplication<Application>()
        val scopeBase = latest ?: snapshot
        var devicePermissionGrants = emptyMap<AgentScope, Int>()
        val result = if (!canRequest) ModelResult.Failure("发送前模型或会话范围发生变化，本次未连接服务。")
        else if (endpoint == null || source == null) ModelResult.Failure("模型凭据不可用。请打开模型管理检查配置。") else {
            val history = checkNotNull(latest).remoteHistory(session.id, source) + turn
            val topics = remoteDeviceTopics(turn.body)
            devicePermissionGrants = (topics + AgentScope.SOCIAL_READ).filter(latest::allowsAgentRemote)
                .associateWith { app.deviceContextGrant(it) }
            val deviceContext = buildRemoteDeviceContext(latest, turn.body, topics)
            val checkScope = {
                latest.remoteReplyScopeValid(data.value, profile, session.id, turn) &&
                    devicePermissionGrants.all { (topic, level) -> app.deviceContextGrant(topic) == level }
            }
            withContext(Dispatchers.IO) {
                client.forRequest().request(
                    scopeValid = checkScope,
                    endpoint = endpoint,
                    history = history.map { it.copy(tag = if (it.tag == "remote") "agent" else "user") },
                    memories = latest.remoteMemories(),
                    imageDataUrls = imageDataUrls,
                    replyId = replyId,
                    userName = latest.option("name"),
                    today = today,
                    deviceContext = deviceContext,
                    tools = tools,
                    toolExecutor = if (tools != null) {
                        { call ->
                            val current = checkNotNull(data.value)
                            if (!checkScope()) RemoteToolExecOutcome(call.id, toolError("scope_changed", "模型、会话或授权已变更。"))
                            else if (call.name in setOf("read_social_messages", "reply_social_message") &&
                                !app.isDevicePermissionEnabled(PERM_KEY_NOTIFICATION_LISTENER, NotificationListenerAccess.granted(app), current)
                            ) RemoteToolExecOutcome(call.id, toolError("permission_denied", "通知访问已关闭。"))
                            else executeRemoteToolCall(call, current, today, collected)
                        }
                    } else null,
                    capabilitiesSummary = capabilitiesSummary,
                    nowTime = LocalTime.now(),
                    fallbackTextOnProposalsOnly = {
                        val count = collected.totalCount
                        if (count > 0) "已为你准备好 $count 项待确认操作，核对后点下方确认即可。" else null
                    },
                    hosted = hostedRequest,
                )
            }
        }
        val usageEntry = if (result is ModelResult.Reply && profile != null) usage(profile, "API 返回值", result) else null
        var commitResult = RemoteTurnCommitResult(committed = false)
        store.write {
            val permissionsIntact = devicePermissionGrants.all { (topic, level) -> app.deviceContextGrant(topic) == level }
            commitResult = commitRemoteModelTurn(
                initialScope = scopeBase,
                profile = profile,
                source = source,
                sessionId = session.id,
                turn = turn,
                replyId = replyId,
                result = result,
                uploadedPhotos = uploadedPhotos,
                hasImageUploads = imageDataUrls.isNotEmpty(),
                proposals = collected.proposals,
                deviceProposals = collected.deviceProposals,
                hostedRequest = hostedRequest,
                usageEntry = usageEntry,
                extraScopeValid = permissionsIntact,
            )
        }
        if (commitResult.committed && result is ModelResult.Reply) {
            result.preservedAssistantJson?.let { raw ->
                if (client.isInitialized()) client.value.rememberPreservedAssistantMessage(replyId, raw)
            }
        } else if (commitResult.droppedStaleReply && result is ModelResult.Reply) {
            notify("模型、会话或授权已变更，已忽略迟到的回复。")
        }
        val hasProposals = commitResult.committed && result is ModelResult.Reply && collected.totalCount > 0
        animate(
            when {
                commitResult.droppedStaleReply && result is ModelResult.Reply -> WhaleMotion.IDLE
                !commitResult.committed || result !is ModelResult.Reply -> WhaleMotion.ERROR
                hasProposals -> WhaleMotion.WAIT
                else -> WhaleMotion.SUCCESS
            },
        )
    }

    fun saveModel(
        id: String, editing: Boolean, name: String, address: String, model: String, secret: String,
        reasoningEffort: String, onDone: (Boolean) -> Unit,
    ) = launch {
        var saved = false
        try {
            require(name.isNotBlank() && model.isNotBlank() && ModelEndpoint.url(address) != null)
            val cleanKey = secret.trim()
            require(cleanKey.isEmpty() || isModelApiKey(cleanKey))
            val freshKey = if (cleanKey.isEmpty()) null else withContext(Dispatchers.IO) { KeyVault.encrypt(cleanKey) }
            store.write {
                val current = checkNotNull(data.value)
                val previous = current.modelProfiles().firstOrNull { it.id == id }
                if (editing != (previous != null)) return@write
                val key = freshKey ?: previous?.takeIf { it.canReuseKey(address) }?.encryptedKey ?: return@write
                migrateLegacyModel(current)
                val effort = compatibleReasoningEffort(address, model.trim(), reasoningEffort).orEmpty()
                val profile = previous?.edit(name.trim(), address.trim(), model.trim(), key, effort)
                    ?: ModelProfile(id, name.trim(), address.trim(), model.trim(), key, java.util.UUID.randomUUID().toString(), effort)
                saveModelProfile(profile)
                if (current.activeModelProfile()?.id == id && previous?.context != profile.context) {
                    cancelActiveSend()
                    if (client.isInitialized()) client.value.clearPreservedAssistantMessages()
                    resetMemorySharing(clearIndividual = previous == null || !previous.canReuseKey(profile.address) || previous.encryptedKey != profile.encryptedKey)
                    clearAllAgentRemoteDeviceShares()
                    previous?.let { delete("options", "key = ?", arrayOf(MODEL_NO_TOOLS_OPTION_PREFIX + it.context)) }
                }
                saved = true
            }
            notify(if (saved) "模型配置已保存" else "配置已变更或缺少 API Key，请检查后重试。")
        } finally { onDone(saved) }
    }

    fun updateModelSelection(
        id: String,
        modelId: String,
        reasoningEffort: String,
        noticeText: String? = null,
        onDone: (Boolean) -> Unit = {},
    ) = launch {
        var saved = false
        try {
            val cleanModel = modelId.trim()
            if (cleanModel.isEmpty()) return@launch
            store.write {
                val current = checkNotNull(data.value)
                val previous = current.modelProfiles().firstOrNull { it.id == id } ?: return@write
                migrateLegacyModel(current)
                val effort = compatibleReasoningEffort(previous.address, cleanModel, reasoningEffort).orEmpty()
                val updated = previous.edit(previous.name, previous.address, cleanModel, previous.encryptedKey, effort)
                saveModelProfile(updated)
                if (current.activeModelProfile()?.id == id && previous.context != updated.context) {
                    resetMemorySharing(clearIndividual = false)
                    clearAllAgentRemoteDeviceShares()
                    delete("options", "key = ?", arrayOf(MODEL_NO_TOOLS_OPTION_PREFIX + previous.context))
                }
                saved = true
            }
            if (saved && !noticeText.isNullOrBlank()) notify(noticeText)
        } finally {
            onDone(saved)
        }
    }

    internal fun saveCatalogPrefs(
        scope: String,
        prefs: ChannelCatalogPrefs,
        syncProfileId: String? = null,
        syncModelId: String? = null,
        syncEffort: String? = null,
        noticeText: String? = null,
        onDone: () -> Unit = {},
    ) = launch {
        try {
            store.write {
                saveCatalogPrefs(scope, prefs)
                if (syncProfileId != null && !syncModelId.isNullOrBlank()) {
                    val current = data.value
                    val previous = current?.modelProfiles()?.firstOrNull { it.id == syncProfileId }
                    if (previous != null) {
                        migrateLegacyModel(current)
                        val cleanModel = syncModelId.trim()
                        val effort = compatibleReasoningEffort(
                            previous.address,
                            cleanModel,
                            syncEffort ?: previous.reasoningEffort,
                        ).orEmpty()
                        val updated = previous.edit(previous.name, previous.address, cleanModel, previous.encryptedKey, effort)
                        saveModelProfile(updated)
                        if (current.activeModelProfile()?.id == syncProfileId && previous.context != updated.context) {
                            resetMemorySharing(clearIndividual = false)
                            clearAllAgentRemoteDeviceShares()
                        }
                    }
                }
            }
            if (!noticeText.isNullOrBlank()) notify(noticeText)
        } finally {
            onDone()
        }
    }

    internal fun verifyModel(
        profileId: String?,
        address: String,
        modelId: String,
        draftKey: String,
        reasoningEffort: String,
        onDone: (ModelResult) -> Unit,
    ) = launch {
        if (!mutableTesting.compareAndSet(false, true)) {
            onDone(ModelResult.Failure("正在验证另一个模型，请稍候。"))
            return@launch
        }
        val result = try {
            verifyModelRequest(profileId, address, modelId, draftKey, reasoningEffort)
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            ModelResult.Failure("模型验证未完成，请重试。")
        } finally {
            mutableTesting.value = false
        }
        onDone(result)
    }

    private suspend fun verifyModelRequest(
        profileId: String?, address: String, modelId: String, draftKey: String, reasoningEffort: String,
    ): ModelResult {
        val url = ModelEndpoint.url(address) ?: return ModelResult.Failure("请先填写有效的 HTTPS 接口地址。")
        val cleanModel = modelId.trim()
        if (!isValidModelId(cleanModel)) return ModelResult.Failure("模型 ID 格式无效，请检查后重试。")
        if (!isNetworkConnected(getApplication<Application>())) {
            return ModelResult.Failure("当前设备离线，无法验证模型可用性。")
        }
        val saved = profileId?.let { id ->
            data.value?.modelProfiles()?.firstOrNull { it.id == id && it.canReuseKey(address) }
        }?.takeIf { draftKey.isBlank() }
        val secret = if (saved != null) withContext(Dispatchers.IO) {
            runCatching { KeyVault.decrypt(saved.encryptedKey) }.getOrNull().orEmpty()
        } else draftKey.trim()
        if (secret.isEmpty()) return ModelResult.Failure("请先填写或保存当前接入地址的 API Key，再验证是否可用。")
        if (!isModelApiKey(secret)) return ModelResult.Failure("API Key 格式无效，请去除空格或非法字符。")
        if (saved != null && data.value?.modelProfiles()?.none {
                it.id == saved.id && it.canReuseKey(address) && it.encryptedKey == saved.encryptedKey
            } != false) return ModelResult.Failure("保存的 API Key 已变更，请重新验证。")
        val effort = compatibleReasoningEffort(address, cleanModel, reasoningEffort).orEmpty()
        val outcome = client.forRequest().request(ModelEndpoint(url, cleanModel, secret, effort),
            listOf(Entry(Kind.MESSAGE, "", "请回复 OK。", "user")), emptyList())
        if (outcome is ModelResult.Reply && saved != null) {
            store.write { save(usage(saved.copy(model = cleanModel), "模型验证", outcome)) }
        }
        return outcome
    }

    internal suspend fun refreshModelCatalog(id: String, address: String, draftKey: String): List<String> {
        val key = when {
            publicModelCatalog(address) != null -> ""
            draftKey.isNotBlank() -> draftKey.trim()
            else -> withContext(Dispatchers.IO) {
                val saved = data.value?.modelProfiles()?.firstOrNull { it.id == id && it.canReuseKey(address) }
                saved?.let { runCatching { KeyVault.decrypt(it.encryptedKey) }.getOrNull() }.orEmpty()
            }
        }
        return modelCatalog.forRequest().fetch(address, key)
    }

    fun selectModel(id: String?) {
        if (applyingModelSwitch || mutableModelSwitch.value != null) return
        val selection = data.value?.modelSwitchTo(id) ?: return
        if (selection.needsConfirmation) mutableModelSwitch.value = selection
        else applyModelSwitch(selection)
    }

    internal fun dismissModelSwitch() {
        mutableModelSwitch.value = null
    }

    internal fun confirmModelSwitch() {
        val selection = mutableModelSwitch.value ?: return
        dismissModelSwitch()
        applyModelSwitch(selection)
    }

    private fun applyModelSwitch(selection: ModelSwitch) {
        cancelActiveSend()
        if (client.isInitialized()) client.value.clearPreservedAssistantMessages()
        applyingModelSwitch = true
        launch {
            try {
                var saved = false
                store.write {
                    val current = checkNotNull(data.value)
                    if (current.modelSwitchTo(selection.to.id) != selection) return@write
                    migrateLegacyModel(current)
                    resetMemorySharing(clearIndividual = selection.needsConfirmation)
                    clearAllAgentRemoteDeviceShares()
                    option("active_model", selection.to.id.orEmpty())
                    option("model_mode", if (selection.to.id == null) "local" else "remote")
                    saved = true
                }
                notify(if (saved) "已切换至${selection.to.title}" else "模型配置已变化，请重新选择。")
            } finally {
                applyingModelSwitch = false
            }
        }
    }

    fun testModel(id: String) = launch {
        if (mutableTesting.value) return@launch
        mutableTesting.value = true
        try {
            val profile = data.value?.modelProfiles()?.firstOrNull { it.id == id }
            val endpoint = profile?.let { endpoint(it) }
            if (profile == null || endpoint == null) { notify("请先保存有效的模型配置"); return@launch }
            when (val result = client.forRequest().request(endpoint, listOf(Entry(Kind.MESSAGE, "", "请回复 OK。", "user")), emptyList())) {
                is ModelResult.Reply -> {
                    store.write { save(usage(profile, "连接测试", result)) }
                    notify("模型连接成功")
                }
                is ModelResult.Failure -> notify(result.reason)
            }
        } finally { mutableTesting.value = false }
    }

    fun clearModel(id: String, onDone: () -> Unit) = launch {
        if (data.value?.activeModelProfile()?.id == id) {
            cancelActiveSend()
            if (client.isInitialized()) client.value.clearPreservedAssistantMessages()
        }
        store.write {
            val current = checkNotNull(data.value)
            migrateLegacyModel(current)
            deleteModelProfile(id)
            if (current.activeModelProfile()?.id == id) {
                cancelActiveSend()
                if (client.isInitialized()) client.value.clearPreservedAssistantMessages()
                option("active_model", "")
                option("model_mode", "local")
                resetMemorySharing(clearIndividual = true)
                clearAllAgentRemoteDeviceShares()
            }
        }
        onDone()
        notify("已删除模型配置")
    }

    fun saveAccount(
        existing: Entry?,
        name: String,
        type: String,
        targetBalanceCents: Long?,
        note: String,
        onDone: (Boolean) -> Unit,
    ) = launch {
        var saved = false
        var duplicate = false
        var invalidOpening = false
        try {
            val cleanName = name.trim().take(40)
            require(cleanName.isNotEmpty())
            val accountType = if (type in financeAccountTypes) type else "其他"
            val now = System.currentTimeMillis()
            store.write {
                val stored = existing?.let { entry(it.id)?.takeIf { e -> e.kind == Kind.ACCOUNT } }
                if (existing != null && stored == null) return@write
                val others = data.value?.get(Kind.ACCOUNT).orEmpty()
                if (others.any { it.id != existing?.id && !it.flag && it.title.trim() == cleanName }) {
                    duplicate = true
                    return@write
                }
                val opening = when {
                    stored == null -> checkNotNull(targetBalanceCents)
                    targetBalanceCents == null -> stored.amount
                    else -> {
                        val latestBalance = checkNotNull(data.value?.accountSummaries()?.firstOrNull { it.account.id == stored.id }).balance
                        adjustedOpeningBalance(stored.amount, latestBalance, targetBalanceCents)
                    }
                }
                if (opening == null) {
                    invalidOpening = true
                    return@write
                }
                val next = (stored ?: Entry(Kind.ACCOUNT, cleanName, tag = accountType)).copy(
                    title = cleanName,
                    tag = accountType,
                    body = note.trim().take(200),
                    amount = opening,
                    updatedAt = now,
                )
                save(next)
                if (stored == null || SyncPayload.fromEntry(stored) != SyncPayload.fromEntry(next)) {
                    recordLocalSyncChange(next, deleted = false, now = now)
                }
                save(audit(next, if (stored == null) "创建账户" else "更新账户"))
                saved = true
            }
            if (invalidOpening) notify("校准后的期初余额超出可保存范围，账户已保留。")
            else if (duplicate) notify("已存在同名的使用中账户")
            else if (saved) notify(if (existing == null) "账户已创建" else "账户已更新")
            else if (existing != null) notify("该账户已不存在")
        } finally {
            onDone(saved)
        }
    }

    fun toggleArchiveAccount(accountId: String) = launch {
        var archivedNow: Boolean? = null
        var duplicateName = false
        store.write {
            val current = entry(accountId)?.takeIf { it.kind == Kind.ACCOUNT } ?: return@write
            val nextFlag = !current.flag
            if (!nextFlag) {
                val conflict = data.value?.get(Kind.ACCOUNT).orEmpty().any {
                    it.id != current.id && !it.flag && it.title.trim() == current.title.trim()
                }
                if (conflict) {
                    duplicateName = true
                    return@write
                }
            }
            val now = System.currentTimeMillis()
            val updated = current.copy(flag = nextFlag, updatedAt = now)
            save(updated)
            recordLocalSyncChange(updated, deleted = false, now = now)
            save(audit(current, if (nextFlag) "归档账户" else "恢复账户"))
            archivedNow = nextFlag
        }
        if (duplicateName) notify("已有同名的使用中账户，请先重命名后再恢复")
        else archivedNow?.let { notify(if (it) "账户已归档" else "账户已恢复启用") }
    }

    fun seedDefaultAccounts() = launch {
        var added = 0
        store.write {
            val existingNames = data.value?.get(Kind.ACCOUNT).orEmpty().mapTo(HashSet()) { it.title.trim() }
            val now = System.currentTimeMillis()
            defaultAccountPresets.forEachIndexed { index, (name, type) ->
                if (name !in existingNames) {
                    val account = Entry(Kind.ACCOUNT, name, tag = type, createdAt = now + index, updatedAt = now + index)
                    save(account)
                    recordLocalSyncChange(account, deleted = false, now = account.updatedAt)
                    save(audit(account, "创建账户"))
                    added++
                }
            }
        }
        notify(if (added > 0) "已添加常用账户" else "常用账户已存在")
    }

    fun saveMonthlyBudget(cents: Long?) = launch {
        store.write {
            option(FINANCE_BUDGET_OPTION, if (cents != null && cents > 0L) cents.toString() else "")
        }
        notify(if (cents != null && cents > 0L) "月度预算已更新" else "已取消月度预算")
    }

    fun commitFinanceImport(
        preview: FinanceImportPreview,
        skipDuplicates: Boolean,
        fallbackAccountId: String,
        onDone: (Int) -> Unit,
    ) = launch {
        var count = 0
        var reviewChanged = false
        try {
            val now = System.currentTimeMillis()
            store.write {
                val latest = readSnapshot().reviewFinanceImport(preview.validRows, fallbackAccountId)
                if (latest != preview.validRows) {
                    reviewChanged = true
                    return@write
                }
                val rows = latest.filter { !skipDuplicates || !it.duplicate }
                if (rows.isEmpty()) return@write
                val createdRows = ArrayList<Entry>(rows.size)
                rows.forEachIndexed { index, row ->
                    val item = Entry(
                        kind = Kind.FINANCE,
                        title = row.title,
                        body = row.body,
                        tag = row.type,
                        day = row.day,
                        parent = row.effectiveAccountId,
                        amount = row.amount,
                        createdAt = now + index,
                        updatedAt = now + index,
                        reminder = row.category,
                    )
                    save(item)
                    recordLocalSyncChange(item, deleted = false, now = item.updatedAt)
                    createdRows.add(item)
                }
                val batch = Entry(
                    kind = Kind.FINANCE_IMPORT,
                    title = preview.sourceName.take(120),
                    body = financeBatchBody(createdRows),
                    tag = "active",
                    day = LocalDate.now().toString(),
                    amount = createdRows.size.toLong(),
                    createdAt = now + rows.size,
                    updatedAt = now + rows.size,
                )
                save(batch)
                save(audit(batch, "导入账单", "${batch.title} · ${createdRows.size} 笔"))
                count = createdRows.size
            }
            notify(when {
                reviewChanged -> "账单或账户已更新，请核对新的预览后再确认。"
                count == 0 -> "没有可导入的账单记录"
                else -> "已导入 $count 笔账单"
            })
        } finally {
            onDone(count)
        }
    }

    fun revertFinanceImport(batchId: String, onDone: (Boolean) -> Unit = {}) = launch {
        var revertedCount: Int? = null
        try {
            store.write {
                val batch = entry(batchId)?.takeIf { it.kind == Kind.FINANCE_IMPORT && it.tag == "active" } ?: return@write
                val now = System.currentTimeMillis()
                val rows = financeBatchForUndo(batch) { id -> entry(id) } ?: return@write
                for (existing in rows) {
                    check(delete("entries", "id = ? AND kind = ?", arrayOf(existing.id, Kind.FINANCE.name)) == 1)
                    recordLocalSyncChange(existing, deleted = true, now = now)
                }
                val removed = rows.size
                save(batch.copy(tag = "reverted", updatedAt = now))
                save(audit(batch, "撤销账单导入", "${batch.title} · 移除 $removed 笔"))
                revertedCount = removed
            }
            notify(revertedCount?.let { "已撤销本次导入（移除 $it 笔记录）" }
                ?: "批次或账单已变化，未删除任何记录。请逐笔核对。")
        } finally {
            onDone(revertedCount != null)
        }
    }

    data class BatchTrackImportSummary(
        val added: Int,
        val updated: Int,
        val duplicates: Int,
        val firstTrack: Entry?,
    )

    fun importTrack(
        uri: Uri,
        title: String,
        artist: String,
        durationMs: Long,
        replaceTrackId: String?,
        album: String = "",
        albumArtist: String = "",
        year: String = "",
        genre: String = "",
        format: String = "",
        bitrateKbps: Int = 0,
        sampleRateHz: Int = 0,
        fileName: String = "",
        fileSizeBytes: Long = 0L,
        coverFile: String = "",
        accentArgb: Long = 0L,
        secondaryAccentArgb: Long = 0L,
        folderLabel: String = "",
        autoLyrics: String = "",
        onDone: (Entry?) -> Unit,
    ) = launch {
        var result: Entry? = null
        var oldUriToRelease: Uri? = null
        try {
            val now = System.currentTimeMillis()
            val trimmedTitle = title.trim().take(120)
            val cleanArtist = artist.trim().take(120)
            val safeDuration = durationMs.coerceAtLeast(0L)
            val uriStr = uri.toString()
            store.write {
                val tracks = data.value?.get(Kind.TRACK).orEmpty()
                val target = replaceTrackId?.let { id -> entry(id)?.takeIf { it.kind == Kind.TRACK } }
                if (target != null) {
                    if (target.body.isNotEmpty() && target.body != uriStr && tracks.none { it.id != target.id && it.body == target.body }) {
                        oldUriToRelease = target.body.toUri()
                    }
                    val oldMeta = target.trackMeta()
                    val nextMeta = TrackMeta(
                        album = album.ifBlank { oldMeta.album },
                        albumArtist = albumArtist.ifBlank { oldMeta.albumArtist },
                        year = year.ifBlank { oldMeta.year },
                        genre = genre.ifBlank { oldMeta.genre },
                        format = format.ifBlank { oldMeta.format },
                        bitrateKbps = if (bitrateKbps > 0) bitrateKbps else oldMeta.bitrateKbps,
                        sampleRateHz = if (sampleRateHz > 0) sampleRateHz else oldMeta.sampleRateHz,
                        fileName = fileName.ifBlank { oldMeta.fileName },
                        fileSizeBytes = if (fileSizeBytes > 0L) fileSizeBytes else oldMeta.fileSizeBytes,
                        coverFile = if (oldMeta.coverEdited && oldMeta.coverFile.isNotBlank()) oldMeta.coverFile else coverFile.ifBlank { oldMeta.coverFile },
                        coverEdited = oldMeta.coverEdited,
                        accentArgb = if (oldMeta.coverEdited && oldMeta.accentArgb != 0L) oldMeta.accentArgb else if (accentArgb != 0L) accentArgb else oldMeta.accentArgb,
                        secondaryAccentArgb = if (oldMeta.coverEdited && oldMeta.secondaryAccentArgb != 0L) oldMeta.secondaryAccentArgb else if (secondaryAccentArgb != 0L) secondaryAccentArgb else oldMeta.secondaryAccentArgb,
                        folderLabel = folderLabel.ifBlank { oldMeta.folderLabel },
                    ).encode()
                    val updated = target.copy(
                        title = trimmedTitle.ifEmpty { target.title.ifBlank { "本地音频" } },
                        body = uriStr,
                        tag = cleanArtist.ifBlank { target.tag },
                        parent = nextMeta,
                        amount = if (safeDuration > 0) safeDuration else target.amount,
                        updatedAt = now,
                    )
                    save(updated)
                    if (autoLyrics.isNotBlank() && data.value?.option("lyrics.${updated.id}").isNullOrBlank()) {
                        option("lyrics.${updated.id}", autoLyrics.trim().take(32_000))
                    }
                    result = updated
                } else {
                    val existing = tracks.firstOrNull { it.body == uriStr }
                    val oldMeta = existing?.trackMeta() ?: TrackMeta()
                    val nextMeta = TrackMeta(
                        album = album.ifBlank { oldMeta.album },
                        albumArtist = albumArtist.ifBlank { oldMeta.albumArtist },
                        year = year.ifBlank { oldMeta.year },
                        genre = genre.ifBlank { oldMeta.genre },
                        format = format.ifBlank { oldMeta.format },
                        bitrateKbps = if (bitrateKbps > 0) bitrateKbps else oldMeta.bitrateKbps,
                        sampleRateHz = if (sampleRateHz > 0) sampleRateHz else oldMeta.sampleRateHz,
                        fileName = fileName.ifBlank { oldMeta.fileName },
                        fileSizeBytes = if (fileSizeBytes > 0L) fileSizeBytes else oldMeta.fileSizeBytes,
                        coverFile = if (oldMeta.coverEdited && oldMeta.coverFile.isNotBlank()) oldMeta.coverFile else coverFile.ifBlank { oldMeta.coverFile },
                        coverEdited = oldMeta.coverEdited,
                        accentArgb = if (oldMeta.coverEdited && oldMeta.accentArgb != 0L) oldMeta.accentArgb else if (accentArgb != 0L) accentArgb else oldMeta.accentArgb,
                        secondaryAccentArgb = if (oldMeta.coverEdited && oldMeta.secondaryAccentArgb != 0L) oldMeta.secondaryAccentArgb else if (secondaryAccentArgb != 0L) secondaryAccentArgb else oldMeta.secondaryAccentArgb,
                        folderLabel = folderLabel.ifBlank { oldMeta.folderLabel },
                    ).encode()
                    val item = existing?.copy(
                        title = trimmedTitle.ifEmpty { existing.title.ifBlank { "本地音频" } },
                        tag = cleanArtist.ifBlank { existing.tag },
                        parent = nextMeta,
                        amount = if (safeDuration > 0) safeDuration else existing.amount,
                        updatedAt = now,
                    ) ?: Entry(
                        kind = Kind.TRACK,
                        title = trimmedTitle.ifEmpty { "本地音频" },
                        body = uriStr,
                        tag = cleanArtist,
                        parent = nextMeta,
                        amount = safeDuration,
                        createdAt = now,
                        updatedAt = now,
                    )
                    save(item)
                    if (autoLyrics.isNotBlank() && data.value?.option("lyrics.${item.id}").isNullOrBlank()) {
                        option("lyrics.${item.id}", autoLyrics.trim().take(32_000))
                    }
                    result = item
                }
            }
            val app = getApplication<Application>()
            oldUriToRelease?.let { old -> runCatching { app.contentResolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
            val snap = data.value
            MusicPlayerController.syncQueue(app, snap?.get(Kind.TRACK).orEmpty(), snap?.onlineFavoriteKeys().orEmpty())
        } finally {
            onDone(result)
        }
    }

    internal fun importTracksBatch(
        items: List<ExtractedAudioMeta>,
        folderTreeUri: Uri? = null,
        folderLabel: String = "",
        onDone: (BatchTrackImportSummary) -> Unit = {},
    ) = launch {
        var added = 0
        var updated = 0
        var duplicates = 0
        var firstSaved: Entry? = null
        try {
            val now = System.currentTimeMillis()
            store.write {
                val existingByUri = data.value?.get(Kind.TRACK).orEmpty()
                    .associateBy { musicDocumentKey(it.body.toUri()) }.toMutableMap()
                items.forEachIndexed { idx, meta ->
                    val uriStr = meta.uri.toString()
                    val documentKey = musicDocumentKey(meta.uri)
                    val cleanTitle = meta.title.trim().take(120).ifEmpty { "本地音频" }
                    val cleanArtist = meta.artist.trim().take(120)
                    val safeDuration = meta.durationMs.coerceAtLeast(0L)
                    val existing = existingByUri[documentKey]
                    if (existing != null) {
                        val oldMeta = existing.trackMeta()
                        val mergedMeta = TrackMeta(
                            album = meta.album.ifBlank { oldMeta.album },
                            albumArtist = meta.albumArtist.ifBlank { oldMeta.albumArtist },
                            year = meta.year.ifBlank { oldMeta.year },
                            genre = meta.genre.ifBlank { oldMeta.genre },
                            format = meta.format.ifBlank { oldMeta.format },
                            bitrateKbps = if (meta.bitrateKbps > 0) meta.bitrateKbps else oldMeta.bitrateKbps,
                            sampleRateHz = if (meta.sampleRateHz > 0) meta.sampleRateHz else oldMeta.sampleRateHz,
                            fileName = meta.fileName.ifBlank { oldMeta.fileName },
                            fileSizeBytes = if (meta.fileSizeBytes > 0L) meta.fileSizeBytes else oldMeta.fileSizeBytes,
                            coverFile = if (oldMeta.coverEdited && oldMeta.coverFile.isNotBlank()) oldMeta.coverFile else meta.coverFile.ifBlank { oldMeta.coverFile },
                            coverEdited = oldMeta.coverEdited,
                            accentArgb = if (oldMeta.coverEdited && oldMeta.accentArgb != 0L) oldMeta.accentArgb else if (meta.accentArgb != 0L) meta.accentArgb else oldMeta.accentArgb,
                            secondaryAccentArgb = if (oldMeta.coverEdited && oldMeta.secondaryAccentArgb != 0L) oldMeta.secondaryAccentArgb else if (meta.secondaryAccentArgb != 0L) meta.secondaryAccentArgb else oldMeta.secondaryAccentArgb,
                            folderLabel = meta.folderLabel.ifBlank { oldMeta.folderLabel },
                        ).encode()
                        val nextEntry = existing.copy(
                            title = if (existing.title.isBlank()) cleanTitle else existing.title,
                            tag = existing.tag.ifBlank { cleanArtist },
                            parent = mergedMeta,
                            amount = if (safeDuration > 0L) safeDuration else existing.amount,
                            updatedAt = now,
                        )
                        val changed = nextEntry.title != existing.title ||
                            nextEntry.tag != existing.tag ||
                            nextEntry.parent != existing.parent ||
                            nextEntry.amount != existing.amount
                        if (changed) {
                            save(nextEntry)
                            existingByUri[documentKey] = nextEntry
                            updated++
                        } else {
                            duplicates++
                        }
                        if (meta.autoLyrics.isNotBlank() && readOption("lyrics.${existing.id}").isBlank()) {
                            option("lyrics.${existing.id}", meta.autoLyrics.trim().take(32_000))
                        }
                        if (firstSaved == null) firstSaved = nextEntry
                    } else {
                        val encodedMeta = TrackMeta(
                            album = meta.album,
                            albumArtist = meta.albumArtist,
                            year = meta.year,
                            genre = meta.genre,
                            format = meta.format,
                            bitrateKbps = meta.bitrateKbps,
                            sampleRateHz = meta.sampleRateHz,
                            fileName = meta.fileName,
                            fileSizeBytes = meta.fileSizeBytes,
                            coverFile = meta.coverFile,
                            accentArgb = meta.accentArgb,
                            secondaryAccentArgb = meta.secondaryAccentArgb,
                            folderLabel = meta.folderLabel,
                        ).encode()
                        val created = Entry(
                            kind = Kind.TRACK,
                            title = cleanTitle,
                            body = uriStr,
                            tag = cleanArtist,
                            parent = encodedMeta,
                            amount = safeDuration,
                            createdAt = now + idx,
                            updatedAt = now + idx,
                        )
                        save(created)
                        existingByUri[documentKey] = created
                        if (meta.autoLyrics.isNotBlank()) {
                            option("lyrics.${created.id}", meta.autoLyrics.trim().take(32_000))
                        }
                        added++
                        if (firstSaved == null) firstSaved = created
                    }
                }
                if (folderTreeUri != null) {
                    val treeStr = folderTreeUri.toString()
                    val roots = data.value?.musicFolderRoots().orEmpty().toMutableList()
                    val existingIdx = roots.indexOfFirst { it.treeUri == treeStr }
                    val nextRoot = MusicFolderRoot(
                        id = if (existingIdx >= 0) roots[existingIdx].id else "root-" + java.util.UUID.randomUUID().toString().take(8),
                        treeUri = treeStr,
                        label = folderLabel.ifBlank { "音乐文件夹" },
                        trackCount = items.size,
                        updatedAt = now,
                    )
                    if (existingIdx >= 0) roots[existingIdx] = nextRoot else roots.add(0, nextRoot)
                    option(MUSIC_FOLDERS_OPTION, encodeMusicFolderRoots(roots))
                }
            }
            val app = getApplication<Application>()
            val snap = data.value
            MusicPlayerController.syncQueue(app, snap?.get(Kind.TRACK).orEmpty(), snap?.onlineFavoriteKeys().orEmpty())
        } finally {
            onDone(BatchTrackImportSummary(added = added, updated = updated, duplicates = duplicates, firstTrack = firstSaved))
        }
    }

    fun updateTrackMetadata(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        year: String = "",
        genre: String = "",
    ) = launch {
        val cleanTitle = title.trim().take(120)
        if (cleanTitle.isEmpty()) return@launch
        val cleanArtist = artist.trim().take(120)
        val cleanAlbum = album.trim().take(120)
        val cleanYear = year.trim().take(16)
        val cleanGenre = genre.trim().take(48)
        store.write {
            val current = entry(trackId)?.takeIf { it.kind == Kind.TRACK } ?: return@write
            val nextMeta = current.trackMeta().copy(
                album = cleanAlbum,
                year = cleanYear,
                genre = cleanGenre,
            ).encode()
            save(
                current.copy(
                    title = cleanTitle,
                    tag = cleanArtist,
                    parent = nextMeta,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
        val app = getApplication<Application>()
        val snap = data.value
        MusicPlayerController.syncQueue(app, snap?.get(Kind.TRACK).orEmpty(), snap?.onlineFavoriteKeys().orEmpty())
        notify("歌曲信息已保存")
    }

    /** 手动更换单曲专辑封面（自动提取双色流光并标记 coverEdited 防止重读被覆盖）。 */
    fun updateTrackCover(trackId: String, imageUri: Uri) = launch {
        val app = getApplication<Application>()
        val saved = withContext(Dispatchers.IO) { saveManualTrackCover(app, imageUri) }
        saved.onSuccess { (fileName, primary, secondary) ->
            store.write {
                val current = entry(trackId)?.takeIf { it.kind == Kind.TRACK } ?: return@write
                val nextMeta = current.trackMeta().copy(
                    coverFile = fileName,
                    coverEdited = true,
                    accentArgb = primary,
                    secondaryAccentArgb = secondary,
                ).encode()
                save(current.copy(parent = nextMeta, updatedAt = System.currentTimeMillis()))
            }
            val snap = data.value
            MusicPlayerController.syncQueue(app, snap?.get(Kind.TRACK).orEmpty(), snap?.onlineFavoriteKeys().orEmpty())
            notify("专辑封面已更新")
        }.onFailure { err ->
            notify(err.message ?: "更换封面失败，请选择常见图片格式")
        }
    }

    /** 重置单曲手动封面并重新从原音频提取内嵌封面与流光色。 */
    fun resetTrackCover(trackId: String) = launch {
        val app = getApplication<Application>()
        val target = data.value?.get(Kind.TRACK)?.firstOrNull { it.id == trackId } ?: return@launch
        val extracted = withContext(Dispatchers.IO) {
            extractAudioMeta(app, target.body.toUri(), persistPermission = false).getOrNull()
        }
        store.write {
            val current = entry(trackId)?.takeIf { it.kind == Kind.TRACK } ?: return@write
            val nextMeta = current.trackMeta().copy(
                coverFile = extracted?.coverFile.orEmpty(),
                coverEdited = false,
                accentArgb = extracted?.accentArgb ?: 0L,
                secondaryAccentArgb = extracted?.secondaryAccentArgb ?: 0L,
            ).encode()
            save(current.copy(parent = nextMeta, updatedAt = System.currentTimeMillis()))
        }
        val snap = data.value
        MusicPlayerController.syncQueue(app, snap?.get(Kind.TRACK).orEmpty(), snap?.onlineFavoriteKeys().orEmpty())
        notify("已恢复音频内嵌封面")
    }

    /** 单曲 / 批量 / 全库重新读取音频容器标签、内嵌歌词、封面与技术参数。 */
    fun rescanTracksMetadata(
        trackIds: List<String>,
        fillMissingOnly: Boolean = false,
        onProgress: (String) -> Unit = {},
        onDone: (updatedCount: Int, lyricsCount: Int) -> Unit = { _, _ -> },
    ) = launch {
        val app = getApplication<Application>()
        val all = data.value?.get(Kind.TRACK).orEmpty()
        val targets = if (trackIds.isEmpty()) all else all.filter { it.id in trackIds.toHashSet() }
        if (targets.isEmpty()) {
            onDone(0, 0)
            return@launch
        }
        var updatedCount = 0
        var lyricsFound = 0
        val parsedPairs = withContext(Dispatchers.IO) {
            targets.mapIndexedNotNull { idx, entry ->
                onProgress("正在深度解析音频标签（${idx + 1}/${targets.size}）…")
                extractAudioMeta(
                    context = app,
                    uri = entry.body.toUri(),
                    persistPermission = false,
                    knownDisplayName = entry.trackMeta().fileName,
                    folderLabel = entry.trackMeta().folderLabel,
                ).getOrNull()?.let { entry to it }
            }
        }
        val now = System.currentTimeMillis()
        store.write {
            parsedPairs.forEach { (scanned, meta) ->
                val id = scanned.id
                val current = entry(id)?.takeIf { it.kind == Kind.TRACK && it.body == scanned.body } ?: return@forEach
                val old = current.trackMeta()
                val keepManualCover = (old.coverEdited || fillMissingOnly) && old.coverFile.isNotBlank()
                fun text(previous: String, extracted: String) =
                    if (fillMissingOnly) previous.ifBlank { extracted } else extracted.ifBlank { previous }
                fun number(previous: Int, extracted: Int) =
                    if (fillMissingOnly && previous > 0 || extracted <= 0) previous else extracted
                val nextMeta = TrackMeta(
                    album = text(old.album, meta.album),
                    albumArtist = text(old.albumArtist, meta.albumArtist),
                    year = text(old.year, meta.year),
                    genre = text(old.genre, meta.genre),
                    format = text(old.format, meta.format),
                    bitrateKbps = number(old.bitrateKbps, meta.bitrateKbps),
                    sampleRateHz = number(old.sampleRateHz, meta.sampleRateHz),
                    fileName = meta.fileName.ifBlank { old.fileName },
                    fileSizeBytes = if (meta.fileSizeBytes > 0L) meta.fileSizeBytes else old.fileSizeBytes,
                    coverFile = if (keepManualCover) old.coverFile else meta.coverFile.ifBlank { old.coverFile },
                    coverEdited = old.coverEdited,
                    accentArgb = if (keepManualCover && old.accentArgb != 0L) old.accentArgb else if (meta.accentArgb != 0L) meta.accentArgb else old.accentArgb,
                    secondaryAccentArgb = if (keepManualCover && old.secondaryAccentArgb != 0L) old.secondaryAccentArgb else if (meta.secondaryAccentArgb != 0L) meta.secondaryAccentArgb else old.secondaryAccentArgb,
                    folderLabel = old.folderLabel.ifBlank { meta.folderLabel },
                ).encode()
                val nextEntry = current.copy(
                    title = text(current.title, meta.title),
                    tag = text(current.tag, meta.artist),
                    parent = nextMeta,
                    amount = if (meta.durationMs > 0L && (!fillMissingOnly || current.amount <= 0L)) meta.durationMs else current.amount,
                )
                if (nextEntry != current) save(nextEntry.copy(updatedAt = now))
                updatedCount++
                if (meta.autoLyrics.isNotBlank() && readOption("lyrics.$id").isBlank()) {
                    option("lyrics.$id", meta.autoLyrics.trim().take(32_000))
                    lyricsFound++
                }
            }
        }
        val snap = data.value
        MusicPlayerController.syncQueue(app, snap?.get(Kind.TRACK).orEmpty(), snap?.onlineFavoriteKeys().orEmpty())
        onDone(updatedCount, lyricsFound)
    }

    /** 持久化曲库自定义顺序（供拖动排序与批量上移/下移/置顶/置底复用）。 */
    fun saveTrackOrder(orderedIds: List<String>) = launch {
        store.write {
            option(MUSIC_TRACK_ORDER_OPTION, encodeTrackOrder(orderedIds))
        }
    }

    fun moveTracksOrder(orderedIds: List<String>, selectedIds: Set<String>, direction: BatchMoveDirection) = launch {
        val next = moveSelectedIdsInOrder(orderedIds, selectedIds, direction)
        if (next != orderedIds) {
            store.write { option(MUSIC_TRACK_ORDER_OPTION, encodeTrackOrder(next)) }
        }
    }

    fun saveMusicLibrarySortMode(mode: MusicSortMode) = launch {
        store.write { option(MUSIC_LIBRARY_SORT_OPTION, mode.name) }
    }

    fun saveMusicRhythmMode(mode: MusicRhythmMode) = launch {
        store.write { option(MUSIC_RHYTHM_MODE_OPTION, mode.code) }
        notify("律动光效已切换为：${mode.label}")
    }

    fun deleteTracksBatch(trackIds: Set<String>) = launch {
        if (trackIds.isEmpty()) return@launch
        var releasedUris = emptyList<Uri>()
        var removedCount = 0
        store.write {
            val allTracks = data.value?.get(Kind.TRACK).orEmpty()
            val removing = allTracks.filter { it.id in trackIds }
            if (removing.isEmpty()) return@write
            val removingIds = removing.mapTo(hashSetOf()) { it.id }
            val remainingUris = allTracks.filter { it.id !in removingIds }.mapTo(hashSetOf()) { it.body }
            releasedUris = removing.map { it.body }.filter { it.isNotEmpty() && it !in remainingUris }.distinct().map { it.toUri() }
            removing.forEach { current ->
                delete("entries", "id = ?", arrayOf(current.id))
                delete("options", "key = ?", arrayOf("lyrics.${current.id}"))
                delete("options", "key = ?", arrayOf("$MUSIC_LYRIC_OFFSET_PREFIX${current.id}"))
                removedCount++
            }
            val currentPlaylists = parseLocalPlaylists(readOption(MUSIC_PLAYLISTS_OPTION))
            val pruned = currentPlaylists.map { pl ->
                pruneLocalTracksFromPlaylist(pl, removingIds)
            }
            if (pruned != currentPlaylists) {
                option(MUSIC_PLAYLISTS_OPTION, encodeLocalPlaylists(pruned))
            }
            val savedTrackOrder = parseTrackOrder(readOption(MUSIC_TRACK_ORDER_OPTION))
            val prunedOrder = savedTrackOrder.filterNot { it in removingIds }
            if (prunedOrder.size != savedTrackOrder.size) {
                option(MUSIC_TRACK_ORDER_OPTION, encodeTrackOrder(prunedOrder))
            }
            recordFavoriteOrderRemoved(removingIds.mapTo(hashSetOf()) { "${MusicTrackSource.LOCAL.code}:$it" })
        }
        val app = getApplication<Application>()
        val resolver = app.contentResolver
        releasedUris.forEach { uri -> runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        MusicPlayerController.syncQueue(app, data.value?.get(Kind.TRACK).orEmpty())
        if (removedCount > 0) notify("已从曲库移除 $removedCount 首（原音频文件保留）")
    }

    fun removeMusicFolderRoot(rootId: String) = launch {
        var removedTreeUri: String? = null
        store.write {
            val roots = data.value?.musicFolderRoots().orEmpty()
            val target = roots.firstOrNull { it.id == rootId } ?: return@write
            removedTreeUri = target.treeUri
            option(MUSIC_FOLDERS_OPTION, encodeMusicFolderRoots(roots.filterNot { it.id == rootId }))
        }
        if (removedTreeUri != null) {
            notify("已移除目录记录（曲目与原文件保留）")
        }
    }

    fun toggleFavoriteTrack(trackId: String) = launch {
        var nowFavorite: Boolean? = null
        store.write {
            val track = entry(trackId)?.takeIf { it.kind == Kind.TRACK } ?: return@write
            val next = !track.flag
            val now = System.currentTimeMillis()
            save(track.copy(flag = next, updatedAt = now))
            val key = "${MusicTrackSource.LOCAL.code}:$trackId"
            if (next) recordFavoriteOrderAdded(listOf(key), nowMillis = now)
            else recordFavoriteOrderRemoved(setOf(key))
            nowFavorite = next
        }
        val app = getApplication<Application>()
        val snap = data.value
        MusicPlayerController.syncQueue(app, snap?.get(Kind.TRACK).orEmpty(), snap?.onlineFavoriteKeys().orEmpty())
        nowFavorite?.let { notify(if (it) "已添加到收藏" else "已取消收藏") }
    }

    fun toggleOnlineFavorite(track: OnlineMusicTrack) = launch {
        val key = track.compositeKey
        var nowFav = false
        store.write {
            nowFav = key !in parseOnlineFavoriteKeys(readOption(MUSIC_ONLINE_FAVORITES_OPTION))
            if (nowFav) updateOnlineFavorites(added = listOf(track))
            else updateOnlineFavorites(removed = setOf(key))
        }
        refreshPlaybackFavorites()
        notify(if (nowFav) "已加入综合收藏" else "已取消收藏")
    }

    internal fun addToCombinedFavorites(entries: List<PlaylistEntryRef>, reverseBatchOrder: Boolean = false) = launch {
        if (entries.isEmpty()) return@launch
        store.write {
            val now = System.currentTimeMillis()
            val existingOnline = parseOnlineFavoriteKeys(readOption(MUSIC_ONLINE_FAVORITES_OPTION))
            val newlyFavoritedKeys = ArrayList<String>()
            val onlineToAdd = ArrayList<OnlineMusicTrack>()
            entries.distinctBy { it.compositeKey }.forEach { ref ->
                if (ref.source == MusicTrackSource.LOCAL) {
                    entry(ref.id)?.takeIf { it.kind == Kind.TRACK && !it.flag }?.let {
                        save(it.copy(flag = true, updatedAt = now))
                        newlyFavoritedKeys.add(ref.compositeKey)
                    }
                } else {
                    val snap = ref.snapshot ?: return@forEach
                    onlineToAdd.add(snap)
                    if (snap.compositeKey !in existingOnline) {
                        newlyFavoritedKeys.add(snap.compositeKey)
                    }
                }
            }
            if (onlineToAdd.isNotEmpty()) {
                updateOnlineFavorites(added = onlineToAdd, reverseBatchOrder = reverseBatchOrder, updateOrder = false)
            }
            if (newlyFavoritedKeys.isNotEmpty()) {
                recordFavoriteOrderAdded(newlyFavoritedKeys, nowMillis = now, reverseBatchOrder = reverseBatchOrder)
            }
        }
        refreshPlaybackFavorites()
        notify("已加入综合收藏")
    }

    internal fun removeFromCombinedFavorites(keys: Set<String>) = launch {
        if (keys.isEmpty()) return@launch
        store.write {
            val localPrefix = "${MusicTrackSource.LOCAL.code}:"
            keys.filter { it.startsWith(localPrefix) }.forEach { key ->
                entry(key.removePrefix(localPrefix))?.takeIf { it.kind == Kind.TRACK && it.flag }?.let {
                    save(it.copy(flag = false, updatedAt = System.currentTimeMillis()))
                }
            }
            val online = keys.filterNot { it.startsWith(localPrefix) }.toSet()
            if (online.isNotEmpty()) updateOnlineFavorites(removed = online, updateOrder = false)
            recordFavoriteOrderRemoved(keys)
        }
        refreshPlaybackFavorites()
        notify("已取消收藏 ${keys.size} 首")
    }

    private fun refreshPlaybackFavorites() {
        val snap = store.state.value
        MusicPlayerController.syncQueue(getApplication<Application>(), snap?.get(Kind.TRACK).orEmpty(), snap?.onlineFavoriteKeys().orEmpty())
    }

    private suspend fun rememberKnownFavorites(tracks: List<OnlineMusicTrack>) {
        val snapshot = store.state.value ?: return
        val keys = snapshot.onlineFavoriteKeys()
        val saved = parseOnlineFavoriteTracks(snapshot.option(MUSIC_FAVORITE_TRACKS_OPTION))
        val missing = tracks.filter { it.compositeKey in keys && it.compositeKey !in saved }
        if (missing.isEmpty()) return
        store.write {
            val current = parseOnlineFavoriteKeys(readOption(MUSIC_ONLINE_FAVORITES_OPTION))
            val existing = parseOnlineFavoriteTracks(readOption(MUSIC_FAVORITE_TRACKS_OPTION))
            val known = missing.filter { it.compositeKey in current && it.compositeKey !in existing }
            if (known.isNotEmpty()) updateOnlineFavorites(added = known)
        }
    }

    fun toggleCurrentPlaybackFavorite() {
        val playback = MusicPlayerController.state.value
        if (playback.trackId.isEmpty()) return
        if (playback.source == MusicTrackSource.LOCAL) {
            toggleFavoriteTrack(playback.trackId)
        } else {
            val item = playback.queueItems.firstOrNull { it.queueEntryId == playback.currentQueueEntryId }
            toggleOnlineFavorite(
                item?.onlineTrackSnapshot() ?: OnlineMusicTrack(
                    source = playback.source,
                    id = playback.trackId,
                    title = playback.title.ifBlank { "在线曲目" },
                    artist = playback.artist,
                    album = playback.album,
                    durationMs = playback.durationMs.toLong(),
                    coverUrl = playback.coverUrl,
                ),
            )
        }
    }

    fun saveTrackLyrics(trackId: String, lyrics: String) = launch {
        val cleaned = lyrics.trim().take(32_000)
        store.write {
            if (cleaned.isEmpty()) delete("options", "key = ?", arrayOf("lyrics.$trackId"))
            else option("lyrics.$trackId", cleaned)
        }
        notify(if (cleaned.isEmpty()) "已清除歌词" else "歌词已保存")
    }

    fun saveLyricOffset(trackId: String, offsetMs: Int) = launch {
        val clamped = clampLyricOffsetMs(offsetMs)
        store.write {
            if (clamped == 0) delete("options", "key = ?", arrayOf("$MUSIC_LYRIC_OFFSET_PREFIX$trackId"))
            else option("$MUSIC_LYRIC_OFFSET_PREFIX$trackId", clamped.toString())
        }
    }

    fun createLocalPlaylist(
        name: String,
        initialTrackIds: List<String> = emptyList(),
        combined: Boolean = false,
        initialEntries: List<PlaylistEntryRef> = emptyList(),
        onDone: (LocalPlaylist?) -> Unit = {},
    ) = launch {
        val clean = name.trim().take(60)
        if (clean.isEmpty()) {
            onDone(null)
            return@launch
        }
        var created: LocalPlaylist? = null
        store.write {
            val current = parseLocalPlaylists(readOption(MUSIC_PLAYLISTS_OPTION))
            val now = System.currentTimeMillis()
            val rawEntries = if (initialEntries.isNotEmpty()) {
                initialEntries.distinctBy { it.compositeKey }
            } else {
                initialTrackIds.distinct().map { PlaylistEntryRef(MusicTrackSource.LOCAL, it) }
            }
            val resolvedEntries = stampInitialPlaylistEntries(rawEntries, nowMillis = now)
            val isCombined = combined || resolvedEntries.any { it.source != MusicTrackSource.LOCAL }
            val localIds = resolvedEntries.filter { it.source == MusicTrackSource.LOCAL }.map { it.id }
            val playlist = LocalPlaylist(
                name = clean,
                trackIds = localIds,
                combined = isCombined,
                entries = if (isCombined || resolvedEntries.any { it.addedAt > 0L }) resolvedEntries else emptyList(),
                sortMode = PlaylistSortMode.MANUAL,
                createdAt = now,
                updatedAt = now,
            )
            option(MUSIC_PLAYLISTS_OPTION, encodeLocalPlaylists(listOf(playlist) + current))
            created = playlist
        }
        created?.let { notify("歌单「${it.name}」已创建") }
        onDone(created)
    }

    fun renameLocalPlaylist(playlistId: String, newName: String) = launch {
        val clean = newName.trim().take(60)
        if (clean.isEmpty()) return@launch
        store.write {
            val current = data.value?.localPlaylists().orEmpty()
            val now = System.currentTimeMillis()
            val next = current.map { if (it.id == playlistId) it.copy(name = clean, updatedAt = now) else it }
            option(MUSIC_PLAYLISTS_OPTION, encodeLocalPlaylists(next))
        }
        notify("歌单名称已更新")
    }

    fun deleteLocalPlaylist(playlistId: String) = launch {
        store.write {
            val current = data.value?.localPlaylists().orEmpty()
            option(MUSIC_PLAYLISTS_OPTION, encodeLocalPlaylists(current.filterNot { it.id == playlistId }))
        }
        notify("已删除歌单")
    }

    fun addEntriesToPlaylist(
        playlistId: String,
        newEntries: List<PlaylistEntryRef>,
        reverseBatchOrder: Boolean = false,
    ) = launch {
        if (newEntries.isEmpty()) return@launch
        var addedCount = 0
        var targetName = ""
        store.write {
            val current = parseLocalPlaylists(readOption(MUSIC_PLAYLISTS_OPTION))
            val now = System.currentTimeMillis()
            val next = current.map { pl ->
                if (pl.id != playlistId) pl else {
                    targetName = pl.name
                    val resolved = pl.resolvedEntries()
                    val merged = prependEntriesToPlaylist(
                        existing = resolved,
                        additions = newEntries,
                        nowMillis = now,
                        reverseBatchOrder = reverseBatchOrder,
                    )
                    addedCount = merged.size - resolved.size
                    val isCombined = pl.combined || merged.any { it.source != MusicTrackSource.LOCAL }
                    pl.copy(
                        trackIds = merged.filter { it.source == MusicTrackSource.LOCAL }.map { it.id },
                        combined = isCombined,
                        entries = if (isCombined || merged.any { it.addedAt > 0L }) merged else emptyList(),
                        updatedAt = now,
                    )
                }
            }
            option(MUSIC_PLAYLISTS_OPTION, encodeLocalPlaylists(next))
        }
        if (targetName.isNotEmpty()) {
            notify(if (addedCount > 0) "已将 $addedCount 首添加到「$targetName」" else "所选歌曲已在「$targetName」中")
        }
    }

    fun reorderPlaylistEntries(playlistId: String, orderedEntries: List<PlaylistEntryRef>) = launch {
        store.write {
            if (playlistId == COMBINED_FAVORITES_ID) {
                val existingTs = parseFavoriteOrder(readOption(MUSIC_COMBINED_FAVORITES_ORDER_OPTION)).toMap()
                val seen = HashSet<String>()
                val nextOrder = buildList {
                    orderedEntries.forEach { ref ->
                        val key = ref.compositeKey
                        if (seen.add(key)) {
                            add(key to (existingTs[key] ?: ref.addedAt))
                        }
                    }
                    existingTs.forEach { (key, ts) ->
                        if (seen.add(key)) add(key to ts)
                    }
                }
                option(MUSIC_COMBINED_FAVORITES_ORDER_OPTION, encodeFavoriteOrder(nextOrder))
                return@write
            }
            val current = parseLocalPlaylists(readOption(MUSIC_PLAYLISTS_OPTION))
            val now = System.currentTimeMillis()
            val next = current.map { pl ->
                if (pl.id != playlistId) pl else {
                    val existing = pl.resolvedEntries().associateBy { it.compositeKey }
                    val requested = orderedEntries.mapNotNull { existing[it.compositeKey] }.distinctBy { it.compositeKey }
                    val sortedKeys = requested.mapTo(hashSetOf()) { it.compositeKey }
                    val distinct = requested + existing.values.filterNot { it.compositeKey in sortedKeys }
                    val isCombined = pl.combined || distinct.any { it.source != MusicTrackSource.LOCAL }
                    pl.copy(
                        trackIds = distinct.filter { it.source == MusicTrackSource.LOCAL }.map { it.id },
                        combined = isCombined,
                        entries = if (isCombined || distinct.any { it.addedAt > 0L }) distinct else emptyList(),
                        updatedAt = now,
                    )
                }
            }
            option(MUSIC_PLAYLISTS_OPTION, encodeLocalPlaylists(next))
        }
    }

    fun savePlaylistSortMode(playlistId: String, sortMode: PlaylistSortMode) = launch {
        store.write {
            if (playlistId == COMBINED_FAVORITES_ID) {
                if (sortMode == PlaylistSortMode.MANUAL) {
                    delete("options", "key = ?", arrayOf(MUSIC_COMBINED_FAVORITES_SORT_OPTION))
                } else {
                    option(MUSIC_COMBINED_FAVORITES_SORT_OPTION, sortMode.code)
                }
                return@write
            }
            val current = parseLocalPlaylists(readOption(MUSIC_PLAYLISTS_OPTION))
            val next = current.map { pl ->
                if (pl.id == playlistId && pl.sortMode != sortMode) pl.copy(sortMode = sortMode) else pl
            }
            if (next != current) {
                option(MUSIC_PLAYLISTS_OPTION, encodeLocalPlaylists(next))
            }
        }
    }

    fun removePlaylistEntries(playlistId: String, compositeKeys: Set<String>) = launch {
        if (compositeKeys.isEmpty()) return@launch
        store.write {
            val current = parseLocalPlaylists(readOption(MUSIC_PLAYLISTS_OPTION))
            val now = System.currentTimeMillis()
            val next = current.map { pl ->
                if (pl.id != playlistId) pl else {
                    val kept = pl.resolvedEntries().filterNot { it.compositeKey in compositeKeys }
                    val isCombined = pl.combined || kept.any { it.source != MusicTrackSource.LOCAL }
                    pl.copy(
                        trackIds = kept.filter { it.source == MusicTrackSource.LOCAL }.map { it.id },
                        combined = isCombined,
                        entries = if (isCombined || kept.any { it.addedAt > 0L }) kept else emptyList(),
                        updatedAt = now,
                    )
                }
            }
            option(MUSIC_PLAYLISTS_OPTION, encodeLocalPlaylists(next))
        }
        notify("已从歌单移除 ${compositeKeys.size} 首")
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        removePlaylistEntries(playlistId, setOf("${MusicTrackSource.LOCAL.code}:$trackId"))
    }

    /** 导出本地/综合歌单为标准 M3U8 歌单文件（含 #EXTINF 元数据与文件名/URI）。 */
    fun exportPlaylistM3u(playlist: LocalPlaylist, uri: Uri) = launch {
        val snap = data.value ?: return@launch
        val tracksById = snap[Kind.TRACK].associateBy { it.id }
        val text = renderM3uPlaylist(playlist, tracksById)
        withContext(Dispatchers.IO) {
            checkNotNull(getApplication<Application>().contentResolver.openOutputStream(uri, "wt"))
                .bufferedWriter(Charsets.UTF_8).use { it.write(text) }
        }
        notify("歌单「${playlist.name}」已导出为 M3U 文件")
    }

    /** 导入外部 .m3u/.m3u8 歌单（自动匹配本地曲库及三平台在线链接，含 #WB-TRACK 快照）。 */
    fun importM3uPlaylist(uri: Uri) = launch {
        val app = getApplication<Application>()
        val resolver = app.contentResolver
        val (name, rawText) = withContext(Dispatchers.IO) {
            var displayName = "导入歌单"
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) displayName = c.getString(0).orEmpty().substringBeforeLast('.').ifBlank { "导入歌单" }
            }
            val text = resolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            displayName to text
        }
        val tracks = data.value?.get(Kind.TRACK).orEmpty()
        val parsed = parseM3uPlaylist(rawText, tracks)
        if (parsed.entries.isEmpty()) {
            notify("未在该 M3U 文件中匹配到可导入的曲目，请先导入对应本地音频。")
            return@launch
        }
        val isCombined = parsed.entries.any { it.source != MusicTrackSource.LOCAL }
        createLocalPlaylist(name = name.take(60), combined = isCombined, initialEntries = parsed.entries) { created ->
            if (created != null) {
                val skippedText = if (parsed.skippedCount > 0) "（跳过未匹配 ${parsed.skippedCount} 条）" else ""
                notify("已导入歌单「${created.name}」：共 ${parsed.entries.size} 首$skippedText")
            }
        }
    }

    // ==================== 0.29.0-dev 三平台在线音乐账号与数据接口 ====================

    private suspend fun commitMusicVerification(expected: MusicAccountRecord, updated: MusicAccountRecord): Boolean {
        val key = MusicAccountRecord.optionKey(expected.platform)
        var committed = false
        store.write {
            val current = MusicAccountRecord.decode(expected.platform, readOption(key))
            if (MusicAccountPolicy.canCommitBackgroundUpdate(current, expected)) {
                option(key, updated.encode())
                committed = true
            }
        }
        return committed
    }

    /** 加密保存任意平台凭据后立即做官方验活（含会员状态读取、防覆盖 revision、风控代际号递增）。 */
    fun saveMusicAccountCookie(
        platform: MusicPlatform,
        rawCookie: String,
        origin: MusicCredentialOrigin,
        onDone: (Boolean) -> Unit = {},
    ) = launch {
        val normalized = MusicAccountPolicy.normalizeCookie(platform, rawCookie)
        if (normalized.isFailure) {
            notify(normalized.exceptionOrNull()?.message ?: "Cookie 格式不正确")
            onDone(false)
            return@launch
        }
        if (!musicVerificationInFlight.add(platform)) {
            notify(platform.label + "正在验证，请稍后重试")
            onDone(false)
            return@launch
        }
        val cleanCookie = normalized.getOrThrow()
        mutableMusicBusyPlatform.value = platform
        var ok = false
        try {
            val optKey = MusicAccountRecord.optionKey(platform)
            val previous = data.value?.musicAccount(platform)?.takeIf { it.state == MusicAccountState.VERIFIED }
            val now = System.currentTimeMillis()
            val pendingRecord = withContext(Dispatchers.IO) {
                MusicAccountVault.encryptRecord(
                    platform = platform,
                    normalizedCookie = cleanCookie,
                    state = MusicAccountState.UNVERIFIED,
                    origin = origin,
                    nowMs = now,
                    importCooldownMs = if (origin == MusicCredentialOrigin.QR_TRANSFER) MUSIC_IMPORT_COOLDOWN_MS else 0L,
                )
            }
            if (previous == null) {
                store.write { option(optKey, pendingRecord.encode()) }
                OnlineMusicRepository.invalidatePlatformCache(platform)
            }

            // 立即在线验证并更新会员身份与续期后的 Cookie
            val verifyRes = runCatching { OnlineMusicRepository.verifyAndMaintainAccount(platform, cleanCookie) }
            verifyRes.onSuccess { outcome ->
                val verifiedRecord = withContext(Dispatchers.IO) {
                    val initialHint = if (platform == MusicPlatform.QQMUSIC) {
                        MusicAccountPolicy.parseQqCredentials(cleanCookie).getOrNull()?.accountHint().orEmpty()
                    } else ""
                    MusicAccountVault.encryptRecord(
                        platform = platform,
                        normalizedCookie = outcome.normalizedCookie,
                        state = MusicAccountState.VERIFIED,
                        origin = origin,
                        membership = outcome.membership,
                        nowMs = System.currentTimeMillis(),
                        importCooldownMs = if (origin == MusicCredentialOrigin.QR_TRANSFER) MUSIC_IMPORT_COOLDOWN_MS else 0L,
                        nickname = outcome.nickname,
                        accountHint = outcome.accountHint.ifBlank { initialHint },
                    )
                }
                val committed = if (previous != null) {
                    commitMusicVerification(previous, verifiedRecord)
                } else {
                    commitMusicVerification(pendingRecord, verifiedRecord.copy(revision = pendingRecord.revision))
                }
                if (!committed) return@onSuccess
                OnlineMusicRepository.invalidatePlatformCache(platform)
                if (origin != MusicCredentialOrigin.WEBVIEW && origin != MusicCredentialOrigin.QR_LOGIN) {
                    val badge = outcome.membership.takeUnless { it == MusicMembership.UNKNOWN }?.label
                    notify(listOfNotNull(platform.label + "已连接并验证通过", badge).joinToString(" · "))
                }
                ok = true
            }.onFailure { err ->
                if (err is CancellationException) throw err
                if (previous != null) {
                    notify("新会话验证未通过，保留原有会话")
                    return@onFailure
                }
                val apiErr = err as? MusicApiException
                val nextState = if (apiErr?.code == MusicErrorCode.NOT_LOGGED_IN) {
                    MusicAccountState.EXPIRED
                } else {
                    MusicAccountState.ERROR
                }
                val updated = pendingRecord.copy(
                    state = nextState,
                    lastCheckedAt = System.currentTimeMillis(),
                    lastError = (apiErr?.userMessage ?: "账号验证暂不可用，请稍后重试").take(200),
                )
                if (!commitMusicVerification(pendingRecord, updated)) return@onFailure
                notify(apiErr?.userMessage ?: "${platform.label}凭据已保存但暂未完成联网验证")
            }
        } finally {
            musicVerificationInFlight.remove(platform)
            if (mutableMusicBusyPlatform.value == platform) mutableMusicBusyPlatform.value = null
            onDone(ok)
        }
    }

    /** 导入离线加密二维码扫码得到的桌面端会话包（支持一次导入 1~3 家平台并赋予导入静默冷却期）。 */
    fun importMusicTransferBundle(
        bundle: MusicTransferBundle,
        onDone: (Int) -> Unit = {},
    ) = launch {
        val entries = bundle.accounts.entries.toList()
        if (entries.isEmpty()) {
            notify("转移码中不包含有效的音乐账号")
            onDone(0)
            return@launch
        }
        var imported = 0
        try {
            val now = System.currentTimeMillis()
            val encryptedRecords = withContext(Dispatchers.IO) {
                entries.map { (pf, cookie) ->
                    pf to MusicAccountVault.encryptRecord(
                        platform = pf,
                        normalizedCookie = cookie,
                        state = MusicAccountState.UNVERIFIED,
                        origin = MusicCredentialOrigin.QR_TRANSFER,
                        nowMs = now,
                        importCooldownMs = MUSIC_IMPORT_COOLDOWN_MS,
                    )
                }
            }
            store.write {
                encryptedRecords.forEach { (pf, rec) ->
                    option(MusicAccountRecord.optionKey(pf), rec.encode())
                }
            }
            encryptedRecords.forEach { (pf, _) ->
                OnlineMusicRepository.invalidatePlatformCache(pf)
            }
            imported = encryptedRecords.size

            // 对导入的每个平台依次尝试一次静默验证，若离线或风控则保留已加密凭据不回滚
            var verifiedCount = 0
            for ((pf, savedRec) in encryptedRecords) {
                mutableMusicBusyPlatform.value = pf
                val cookie = bundle.accounts[pf].orEmpty()
                val res = runCatching { OnlineMusicRepository.verifyAndMaintainAccount(pf, cookie) }
                res.onSuccess { outcome ->
                    val verified = withContext(Dispatchers.IO) {
                        MusicAccountVault.encryptRecord(
                            platform = pf,
                            normalizedCookie = outcome.normalizedCookie,
                            state = MusicAccountState.VERIFIED,
                            origin = MusicCredentialOrigin.QR_TRANSFER,
                            membership = outcome.membership,
                            nowMs = System.currentTimeMillis(),
                            importCooldownMs = MUSIC_IMPORT_COOLDOWN_MS,
                            nickname = outcome.nickname,
                            accountHint = outcome.accountHint,
                        )
                    }
                    if (commitMusicVerification(savedRec, verified.copy(revision = savedRec.revision))) verifiedCount++
                }.onFailure { err ->
                    val apiErr = err as? MusicApiException
                    val nextState = if (apiErr?.code == MusicErrorCode.NOT_LOGGED_IN) {
                        MusicAccountState.EXPIRED
                    } else {
                        MusicAccountState.UNVERIFIED
                    }
                    commitMusicVerification(savedRec, savedRec.copy(
                        state = nextState,
                        lastCheckedAt = System.currentTimeMillis(),
                        lastError = (apiErr?.userMessage ?: "账号验证暂不可用，请稍后重试").take(200),
                    ))
                }
            }
            val names = encryptedRecords.joinToString("、") { it.first.shortLabel }
            notify(
                if (verifiedCount == imported) "已导入并验证 $imported 个平台：$names"
                else "已加密导入 $imported 个平台（$names），其中 $verifiedCount 个已立即验证",
            )
        } finally {
            mutableMusicBusyPlatform.value = null
            onDone(imported)
        }
    }

    /** 显式重新验证或静默保活指定平台（带 revision 并发防覆盖与失效熔断）。 */
    fun verifyMusicAccount(platform: MusicPlatform, silent: Boolean = false) = launch {
        val current = data.value?.musicAccount(platform) ?: return@launch
        if (!current.configured) {
            if (!silent) notify("${platform.label}尚未登录")
            return@launch
        }
        if (!musicVerificationInFlight.add(platform)) return@launch
        if (!silent) mutableMusicBusyPlatform.value = platform
        try {
            val rawCookie = withContext(Dispatchers.IO) { MusicAccountVault.decryptCookie(current) }
            if (rawCookie.isEmpty()) {
                val expired = current.copy(state = MusicAccountState.EXPIRED, lastError = "本机安全凭据已失效，请重新登录")
                if (commitMusicVerification(current, expired) && !silent) notify(platform.label + "凭据无法解密，请重新登录")
                return@launch
            }
            val res = runCatching { OnlineMusicRepository.verifyAndMaintainAccount(platform, rawCookie) }
            res.onSuccess { outcome ->
                val now = System.currentTimeMillis()
                val nextMembership = if (outcome.membership != MusicMembership.UNKNOWN) {
                    outcome.membership
                } else if (MusicAccountPolicy.isMembershipFresh(current, now)) {
                    current.membership
                } else MusicMembership.UNKNOWN
                val updated = withContext(Dispatchers.IO) {
                    MusicAccountVault.encryptRecord(
                        platform = platform,
                        normalizedCookie = outcome.normalizedCookie,
                        state = MusicAccountState.VERIFIED,
                        origin = current.origin,
                        membership = nextMembership,
                        nowMs = now,
                        nickname = outcome.nickname.ifBlank { current.nickname },
                        accountHint = outcome.accountHint.ifBlank { current.accountHint },
                    )
                }.copy(revision = current.revision, importCooldownUntil = current.importCooldownUntil)
                if (!commitMusicVerification(current, updated)) return@onSuccess
                if (!silent) {
                    val badge = if (nextMembership != MusicMembership.UNKNOWN) "（${nextMembership.label}）" else ""
                    notify("${platform.label}会话验证有效$badge")
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val apiErr = err as? MusicApiException
                val nextState = if (apiErr?.code == MusicErrorCode.NOT_LOGGED_IN) {
                    MusicAccountState.EXPIRED
                } else if (current.state == MusicAccountState.VERIFIED) {
                    MusicAccountState.VERIFIED
                } else MusicAccountState.ERROR
                val updated = current.copy(
                    state = nextState,
                    lastCheckedAt = System.currentTimeMillis(),
                    lastError = (apiErr?.userMessage ?: "校验未通过，请稍后重试").take(200),
                )
                if (!commitMusicVerification(current, updated)) return@onFailure
                if (!silent) notify(apiErr?.userMessage ?: "${platform.label}验证未通过")
            }
        } finally {
            musicVerificationInFlight.remove(platform)
            if (!silent && mutableMusicBusyPlatform.value == platform) {
                mutableMusicBusyPlatform.value = null
            }
        }
    }

    /** 应用前台按需触发三平台验证与可用续期，达到重试间隔后才发请求。 */
    fun maintainMusicAccountsIfDue() = launch {
        if (!isNetworkConnected(getApplication<Application>())) return@launch
        val snap = data.value ?: return@launch
        val now = System.currentTimeMillis()
        MusicPlatform.entries.forEach { pf ->
            val rec = snap.musicAccount(pf)
            if (MusicAccountPolicy.shouldRunBackgroundMaintain(rec, now)) {
                verifyMusicAccount(pf, silent = true)
            }
        }
    }

    /** 退出指定音乐平台：删除加密凭据、递增 epoch、清理直链缓存并按选项清空该平台离线音频流缓存。 */
    fun logoutMusicAccount(platform: MusicPlatform, clearStreamCache: Boolean = true) = launch {
        val app = getApplication<Application>()
        store.write {
            delete("options", "key = ?", arrayOf(MusicAccountRecord.optionKey(platform)))
        }
        OnlineMusicRepository.invalidatePlatformCache(platform)
        if (clearStreamCache) {
            withContext(Dispatchers.IO) { MusicStreamCacheHolder.evictPlatform(app, platform) }
        }
        notify("已退出${platform.label}并清除本机加密凭据")
    }

    internal suspend fun searchOnlineMusic(platform: MusicPlatform, keyword: String): Result<OnlineSearchBundle> =
        runCatching { OnlineMusicRepository.search(store, platform, keyword) }
            .onSuccess { rememberKnownFavorites(it.songs) }

    internal suspend fun applyOnlineLyricsToLocal(track: Entry, match: OnlineMusicTrack): String? {
        val platform = match.source.toPlatformOrNull() ?: return "该音源不可用"
        val lyrics = OnlineMusicRepository.fetchOnlineLyrics(store, platform, match.id).trim().take(32_000)
        if (parseLyrics(lyrics).lines.isEmpty()) return "未能获取这首歌的歌词，可选择其他版本或音源"
        var error: String? = null
        store.write {
            val current = entry(track.id)?.takeIf { it.kind == Kind.TRACK && it.body == track.body }
            if (current == null) {
                error = "本地曲目已变更，请重新搜索"
                return@write
            }
            val key = "lyrics.${track.id}"
            if (readOption(key).isNotBlank()) {
                error = "本地曲目已有歌词"
                return@write
            }
            option(key, lyrics)
            val meta = current.trackMeta()
            val merged = current.copy(
                tag = current.tag.ifBlank { match.artist },
                parent = if (meta.album.isBlank() && match.album.isNotBlank()) meta.copy(album = match.album).encode() else current.parent,
            )
            if (merged != current) save(merged.copy(updatedAt = System.currentTimeMillis()))
        }
        if (error == null) notify("歌词已关联")
        return error
    }

    internal suspend fun loadOnlineArtist(artist: OnlineArtist): Result<Pair<OnlineArtist, List<OnlineMusicTrack>>> =
        runCatching { OnlineMusicRepository.fetchArtistProfile(store, artist) }
            .onSuccess { rememberKnownFavorites(it.second) }

    internal suspend fun loadOnlineUserPlaylists(platform: MusicPlatform): Result<List<OnlinePlaylist>> =
        runCatching { OnlineMusicRepository.fetchUserPlaylists(store, platform) }

    internal suspend fun loadOnlinePlaylistCoverFallbacks(playlist: OnlinePlaylist): List<String> =
        try {
            OnlineMusicRepository.fetchPlaylistCoverFallbacks(store, playlist)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

    internal suspend fun loadOnlinePlaylistDetail(playlist: OnlinePlaylist): Result<OnlinePlaylistDetail> =
        runCatching { OnlineMusicRepository.fetchPlaylistDetail(store, playlist) }
            .onSuccess { rememberKnownFavorites(it.songs) }

    internal fun lastQqPlaylistDiagnostic(): QqPlaylistSyncDiagnostic? =
        OnlineMusicRepository.lastQqPlaylistDiagnostic

    internal suspend fun resolveQqPlaylistInput(input: String): Result<OnlinePlaylist> =
        runCatching { OnlineMusicRepository.resolveQqPlaylistFromInput(input) }

    fun pairSyncDevice(
        address: String,
        pairingCode: String,
        scopes: Set<SyncScope>,
        onDone: (Boolean) -> Unit = {},
    ) = launch {
        if (mutableSyncing.value != null) {
            notify("当前已有同步操作在进行，请稍候。")
            onDone(false)
            return@launch
        }
        val endpoint = SyncEndpoint.parse(address)
        val cleanCode = pairingCode.trim()
        if (endpoint == null) {
            notify("请输入有效的 HTTPS 同步地址（或本机调试地址 127.0.0.1）。")
            onDone(false)
            return@launch
        }
        if (cleanCode.length < 4) {
            notify("请输入对端提供的配对码。")
            onDone(false)
            return@launch
        }
        if (scopes.isEmpty()) {
            notify("请至少选择一项可同步的数据范围。")
            onDone(false)
            return@launch
        }
        val app = getApplication<Application>()
        if (!isNetworkConnected(app)) {
            notify("当前设备离线，无法完成配对。")
            onDone(false)
            return@launch
        }
        val snapshot = data.value
        for (scope in scopes.filter { it.isSinglePeer }.sortedBy { it.ordinal }) {
            val occupied = snapshot?.activeSyncDevices(scope.kind)?.singleOrNull()
            if (occupied != null && occupied.endpointUrl != endpoint.normalizedUrl) {
                notify("请先撤销当前${scope.label}同步节点，再配对新节点。")
                onDone(false)
                return@launch
            }
        }
        mutableSyncing.value = "pairing"
        var succeeded = false
        try {
            val localDeviceId = snapshot?.option(LOCAL_DEVICE_ID_OPTION)?.ifBlank { null }
                ?: run {
                    var id = ""
                    store.write { id = ensureLocalDeviceId() }
                    id
                }
            val modelLabel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim().ifBlank { "Android 设备" }
            val localName = snapshot?.option("name")?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it · $modelLabel" } ?: modelLabel
            when (val res = syncClient.forRequest().claimPairing(endpoint, cleanCode, localDeviceId, localName.take(60), scopes)) {
                is SyncCallResult.Ok -> {
                    val claim = res.data
                    if (snapshot?.syncDevices.orEmpty().any {
                            it.id == claim.peerDeviceId && it.isActive && it.endpointUrl != endpoint.normalizedUrl
                        }
                    ) {
                        notify("同步节点的设备标识与已配对的其他地址重复，原配对已保留。")
                        return@launch
                    }
                    val encrypted = withContext(Dispatchers.IO) { KeyVault.encrypt(claim.token) }
                    val now = System.currentTimeMillis()
                    store.write {
                        val identity = "${endpoint.normalizedUrl}\n${claim.peerDeviceId}"
                        claim.grantedScopes.filter { it.isSinglePeer }.forEach { scope ->
                            require(allSyncDevices().none { it.id != claim.peerDeviceId && it.supports(scope.kind) })
                            val peerKey = scopePeerOption(scope)
                            if (readOption(peerKey) != identity) {
                                execSQL("UPDATE sync_meta SET version = 0, base_json = '', dirty = 1 WHERE kind = ?", arrayOf(scope.kind.name))
                                option(peerKey, identity)
                            }
                        }
                        val existing = syncDevice(claim.peerDeviceId)
                        if (existing != null) {
                            delete("sync_outbox", "device_id = ?", arrayOf(claim.peerDeviceId))
                            delete("sync_conflicts", "device_id = ?", arrayOf(claim.peerDeviceId))
                        }
                        saveSyncDevice(
                            SyncDevice(
                                id = claim.peerDeviceId,
                                name = claim.peerDeviceName,
                                endpointUrl = endpoint.normalizedUrl,
                                encryptedToken = encrypted,
                                scopes = claim.grantedScopes,
                                status = SyncDeviceStatus.ACTIVE,
                                cursor = "",
                                pairedAt = now,
                                lastSyncAt = 0L,
                                lastError = "",
                            ),
                        )
                        SyncScope.entries.filter { it.isSinglePeer }.forEach { scope ->
                            option(scopeCursorOption(scope, claim.peerDeviceId), "")
                        }
                        claim.grantedScopes.forEach { seedDeviceSyncOutbox(claim.peerDeviceId, it.kind, now) }
                    }
                    succeeded = true
                    notify("已与「${claim.peerDeviceName}」完成配对。")
                }
                is SyncCallResult.Unauthorized -> notify(res.reason)
                is SyncCallResult.Failure -> notify(res.reason)
            }
        } finally {
            mutableSyncing.value = null
            onDone(succeeded)
        }
    }

    fun syncDeviceNow(deviceId: String, onDone: (Boolean) -> Unit = {}) = launch {
        if (mutableSyncing.value != null) {
            notify("已有同步任务在进行，请稍候。")
            onDone(false)
            return@launch
        }
        val snapshot = data.value ?: run { onDone(false); return@launch }
        val device = snapshot.syncDevices.firstOrNull { it.id == deviceId } ?: run {
            notify("未找到该配对设备。")
            onDone(false)
            return@launch
        }
        if (!device.isActive) {
            notify("此设备连接已撤销或凭据已失效，请重新配对。")
            onDone(false)
            return@launch
        }
        val endpoint = SyncEndpoint.parse(device.endpointUrl) ?: run {
            notify("该设备同步地址无效，请撤销后重新配对。")
            onDone(false)
            return@launch
        }
        val app = getApplication<Application>()
        if (!isNetworkConnected(app)) {
            val pending = snapshot.pendingOutboxCount(deviceId)
            store.write {
                syncDevice(deviceId)?.let {
                    saveSyncDevice(it.copy(lastError = "当前设备离线，待重连后同步"))
                }
            }
            notify(if (pending > 0) "当前离线，$pending 项改动已保存在待同步队列。" else "当前设备离线，联网后再试。")
            onDone(false)
            return@launch
        }
        mutableSyncing.value = deviceId
        var succeeded = false
        val dismissedReminders = mutableListOf<String>()
        try {
            val token = withContext(Dispatchers.IO) { runCatching { KeyVault.decrypt(device.encryptedToken) }.getOrNull().orEmpty() }
            if (token.isBlank()) {
                markDeviceAuthRevoked(device, "本机保存的设备凭据不可用，请重新配对。")
                return@launch
            }
            val localDeviceId = snapshot.option(LOCAL_DEVICE_ID_OPTION).ifBlank {
                var created = ""
                store.write { created = ensureLocalDeviceId() }
                created
            }
            var pushedCount = 0
            var appliedCount = 0
            var deletedCount = 0
            var mergedCount = 0
            val conflictEntryIds = linkedSetOf<String>()

            fun collect(outcome: PushPassOutcome.Done) {
                pushedCount += outcome.pushed
                appliedCount += outcome.applied
                deletedCount += outcome.deleted
                mergedCount += outcome.merged
                conflictEntryIds.addAll(outcome.conflictEntryIds)
            }

            for (scope in device.scopes.sortedBy { it.ordinal }) {
                val mergedBefore = mergedCount
                val push = runPushPass(device, scope, endpoint, token, localDeviceId, dismissedReminders)
                if (push !is PushPassOutcome.Done) return@launch
                collect(push)

                val current = data.value ?: return@launch
                val currentDevice = current.syncDevices.firstOrNull { it.matchesAuthorization(device, scope.kind) }
                    ?: return@launch
                val savedCursor = if (scope == SyncScope.TODO) currentDevice.cursor else current.option(scopeCursorOption(scope, deviceId))
                when (val result = syncClient.forRequest().pullRecords(endpoint, token, localDeviceId, savedCursor, scope)) {
                    is SyncCallResult.Unauthorized -> {
                        markDeviceAuthRevoked(device, result.reason)
                        return@launch
                    }
                    is SyncCallResult.Failure -> {
                        store.write {
                            syncDevice(deviceId)?.takeIf { it.matchesAuthorization(device, scope.kind) }?.let {
                                saveSyncDevice(it.copy(lastError = result.reason))
                            }
                        }
                        notify(result.reason)
                        return@launch
                    }
                    is SyncCallResult.Ok -> {
                        val pull = result.data
                        val now = System.currentTimeMillis()
                        var pullOutcome: PullPageApplyResult = PullPageApplyResult.StaleAuth
                        store.write(scheduledWorkChanged = true) {
                            pullOutcome = applyPullPage(device, scope, pull, now)
                        }
                        when (val applied = pullOutcome) {
                            PullPageApplyResult.StaleAuth -> return@launch
                            is PullPageApplyResult.KindConflict -> {
                                val reason = "同步拉取包含与本机其他类型冲突的标识，整批已取消且游标未推进。"
                                store.write {
                                    syncDevice(deviceId)?.takeIf { it.matchesAuthorization(device, scope.kind) }?.let {
                                        saveSyncDevice(it.copy(lastError = reason))
                                    }
                                }
                                notify(reason)
                                return@launch
                            }
                            is PullPageApplyResult.Applied -> {
                                appliedCount += applied.applied
                                deletedCount += applied.deleted
                                mergedCount += applied.merged
                                conflictEntryIds.addAll(applied.conflictEntryIds)
                                dismissedReminders.addAll(applied.dismissedReminderIds)
                            }
                        }
                    }
                }
                if (mergedCount > mergedBefore) {
                    val followUp = runPushPass(device, scope, endpoint, token, localDeviceId, dismissedReminders)
                    if (followUp !is PushPassOutcome.Done) return@launch
                    collect(followUp)
                }
            }

            succeeded = true
            val conflictCount = conflictEntryIds.size
            val summary = buildList {
                if (pushedCount > 0) add("推送 $pushedCount 项")
                if (appliedCount > 0) add("更新 $appliedCount 项")
                if (deletedCount > 0) add("同步删除 $deletedCount 项")
                if (mergedCount > 0) add("自动合并 $mergedCount 项")
                if (conflictCount > 0) add("发现 $conflictCount 项冲突待处理")
            }.joinToString("，")
            notify(if (summary.isEmpty()) "已授权的数据已是最新状态。" else "同步完成：$summary。")
        } finally {
            dismissedReminders.distinct().forEach(reminderScheduler::dismiss)
            mutableSyncing.value = null
            onDone(succeeded)
        }
    }

    private sealed interface PushPassOutcome {
        data object Aborted : PushPassOutcome
        data class Done(
            val pushed: Int,
            val applied: Int,
            val deleted: Int,
            val merged: Int,
            val conflictEntryIds: Set<String>,
        ) : PushPassOutcome
    }

    private suspend fun runPushPass(
        expectedDevice: SyncDevice,
        scope: SyncScope,
        endpoint: SyncEndpoint,
        token: String,
        localDeviceId: String,
        dismissedReminders: MutableList<String>,
    ): PushPassOutcome {
        val deviceId = expectedDevice.id
        val snapshot = data.value ?: return PushPassOutcome.Aborted
        val device = snapshot.syncDevices.firstOrNull { it.matchesAuthorization(expectedDevice, scope.kind) }
            ?: return PushPassOutcome.Aborted
        val ops = snapshot.syncOutbox.filter { it.deviceId == deviceId && it.kind == scope.kind }
            .map { op -> op.forFinanceScope(device.supports(Kind.ACCOUNT)) { snapshot.find(it)?.kind == Kind.ACCOUNT } }
        if (ops.isEmpty()) return PushPassOutcome.Done(0, 0, 0, 0, emptySet())
        return when (val pushRes = syncClient.forRequest().pushOps(endpoint, token, localDeviceId, ops, scope)) {
            is SyncCallResult.Unauthorized -> {
                markDeviceAuthRevoked(expectedDevice, pushRes.reason)
                PushPassOutcome.Aborted
            }
            is SyncCallResult.Failure -> {
                store.write {
                    val latestDevice = syncDevice(deviceId)?.takeIf { it.matchesAuthorization(expectedDevice, scope.kind) }
                        ?: return@write
                    ops.forEach { sent ->
                        val current = outboxOpForEntry(deviceId, sent.entryId)
                        if (current != null && current.opId == sent.opId) {
                            saveOutboxOp(
                                current.copy(
                                    attempts = current.attempts + 1,
                                    lastError = pushRes.reason.take(160),
                                ),
                            )
                        }
                    }
                    saveSyncDevice(latestDevice.copy(lastError = pushRes.reason))
                }
                notify(pushRes.reason)
                PushPassOutcome.Aborted
            }
            is SyncCallResult.Ok -> {
                val now = System.currentTimeMillis()
                var applyResult = PushAckApplyResult(applied = false)
                store.write(scheduledWorkChanged = true) {
                    applyResult = applyPushAcks(expectedDevice, scope, localDeviceId, ops, pushRes.data, now)
                }
                if (!applyResult.applied) return PushPassOutcome.Aborted
                dismissedReminders.addAll(applyResult.dismissedReminderIds)
                PushPassOutcome.Done(
                    pushed = applyResult.pushed,
                    applied = applyResult.remoteApplied,
                    deleted = applyResult.deleted,
                    merged = applyResult.merged,
                    conflictEntryIds = applyResult.conflictEntryIds,
                )
            }
        }
    }

    private suspend fun markDeviceAuthRevoked(expectedDevice: SyncDevice, reason: String) {
        store.write {
            syncDevice(expectedDevice.id)
                ?.takeIf { it.isActive && it.pairedAt == expectedDevice.pairedAt && it.encryptedToken == expectedDevice.encryptedToken }
                ?.let { device ->
                    saveSyncDevice(
                        device.copy(
                            encryptedToken = "",
                            status = SyncDeviceStatus.AUTH_REVOKED,
                            lastError = reason.take(160),
                        ),
                    )
                }
        }
        notify(reason)
    }

    fun revokeSyncDevice(deviceId: String, onDone: (Boolean) -> Unit = {}) = launch {
        if (mutableSyncing.value != null) {
            notify("当前同步正在进行，请稍候再撤销。")
            onDone(false)
            return@launch
        }
        val snapshot = data.value ?: run { onDone(false); return@launch }
        val device = snapshot.syncDevices.firstOrNull { it.id == deviceId } ?: run {
            onDone(false)
            return@launch
        }
        mutableSyncing.value = deviceId
        var remoteNotified = false
        try {
            if (device.isActive && isNetworkConnected(getApplication())) {
                val endpoint = SyncEndpoint.parse(device.endpointUrl)
                val token = withContext(Dispatchers.IO) { runCatching { KeyVault.decrypt(device.encryptedToken) }.getOrNull().orEmpty() }
                val localDeviceId = snapshot.option(LOCAL_DEVICE_ID_OPTION)
                if (endpoint != null && token.isNotBlank() && localDeviceId.isNotBlank()) {
                    remoteNotified = syncClient.forRequest().revokePairing(endpoint, token, localDeviceId) is SyncCallResult.Ok
                }
            }
            store.write { revokeSyncDeviceRecord(deviceId, remoteNotified) }
            notify(
                if (remoteNotified) "已撤销「${device.name}」的设备配对，老凭据已失效。"
                else "已在本地撤销「${device.name}」的配对并清除凭据，对端撤销尚未确认。本机记录已保留。",
            )
            onDone(true)
        } finally {
            mutableSyncing.value = null
        }
    }

    fun removeRevokedDevice(deviceId: String) = launch {
        var removed = false
        store.write {
            val device = syncDevice(deviceId) ?: return@write
            if (device.isActive) return@write
            deleteSyncDevice(deviceId)
            removed = true
        }
        if (removed) notify("已移除已撤销的设备记录。")
    }

    fun resolveSyncConflict(
        conflictId: String,
        resolution: ConflictResolution,
        onDone: (Boolean) -> Unit = {},
    ) = launch {
        if (mutableSyncing.value != null) {
            notify("当前同步正在进行，请稍候再处理冲突。")
            onDone(false)
            return@launch
        }
        mutableSyncing.value = "resolving"
        var outcome = ConflictResolveResult(false)
        try {
            val now = System.currentTimeMillis()
            store.write(scheduledWorkChanged = true) {
                outcome = resolveSyncConflictRecord(conflictId, resolution, now)
            }
            outcome.dismissedReminderIds.forEach(reminderScheduler::dismiss)
            if (outcome.resolved) {
                notify(
                    when (resolution) {
                        ConflictResolution.KEEP_LOCAL -> if (outcome.keptDeleted) "已保持删除状态，待下次同步写回。" else "已保留本机版本，待下次同步写回。"
                        ConflictResolution.USE_REMOTE -> "已采用远端版本。"
                        ConflictResolution.KEEP_BOTH -> if (outcome.keptCopy) "已保留两版，本机内容已存为副本。" else "已采用远端版本。"
                    },
                )
            }
        } finally {
            mutableSyncing.value = null
            onDone(outcome.resolved)
        }
    }

    // Only retain the approved bytes while the system picker is open.
    private var pendingExport: PreparedBackup? = null

    internal fun selectBackupDestination(backup: PreparedBackup) {
        pendingExport = backup
    }

    internal fun finishBackupExport(uri: Uri?) {
        val backup = pendingExport
        pendingExport = null
        if (uri == null) return
        if (backup == null) {
            notify("导出已中断，请重新选择记录。")
            return
        }
        launch {
            try {
                withContext(Dispatchers.IO) {
                    val current = checkNotNull(data.value)
                    if (backup.records.any { current.find(it.id) != it }) return@withContext false
                    val resolver = getApplication<Application>().contentResolver
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(backup.bytes) }
                    checkNotNull(resolver.openInputStream(uri)).use(backup::verify)
                    true
                }.let { verified ->
                    notify(if (verified) "已导出并回读核对 ${backup.records.size} 条记录"
                        else "所选记录已变更，未写入文件，请重新导出。")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notify("写入或回读核对失败，请勿使用这份文件。请更换保存位置后重试。")
            }
        }
    }

    internal fun exportUsageCsv(uri: Uri, csvContent: String) = launch {
        withContext(Dispatchers.IO) {
            checkNotNull(getApplication<Application>().contentResolver.openOutputStream(uri, "wt"))
                .bufferedWriter(Charsets.UTF_8)
                .use { it.write(csvContent) }
        }
        notify("已导出模型用量 CSV")
    }

    internal fun refreshQuotaProvider(provider: UsageProviderId, manual: Boolean = true) = launch {
        refreshQuotaProviderInternal(provider, manual)
    }

    internal fun runDueQuotaMonitors() = launch {
        val snap = data.value ?: return@launch
        val monitors = decodeQuotaMonitors(snap.option(USAGE_MONITORS_OPTION))
        val nowMs = System.currentTimeMillis()
        val due = UsageProviderId.officialProviders.filter { p ->
            val st = monitors[p] ?: return@filter false
            st.enabled && !st.paused && st.nextRefreshMs != null && st.nextRefreshMs <= nowMs
        }
        due.forEach { provider -> refreshQuotaProviderInternal(provider, manual = false) }
    }

    private suspend fun refreshQuotaProviderInternal(provider: UsageProviderId, manual: Boolean) {
        if (!provider.supportsRemoteQuota) return
        val mutex = quotaMutexes[provider] ?: return
        mutex.withLock {
            val app = getApplication<Application>()
            mutableRefreshingQuotas.value = mutableRefreshingQuotas.value + provider
            try {
                val snap = data.value ?: return
                val nowMs = System.currentTimeMillis()
                val profiles = snap.modelProfiles()
                val active = snap.activeModelProfile()
                fun profileFor(target: UsageProviderId): ModelProfile? =
                    active?.takeIf { resolveUsageProviderId(it.address, it.name, it.model) == target }
                        ?: profiles.lastOrNull { resolveUsageProviderId(it.address, it.name, it.model) == target }

                fun decryptOpt(enc: String): String =
                    if (enc.isBlank()) "" else runCatching { KeyVault.decrypt(enc) }.getOrDefault("")

                val outcome: QuotaFetchOutcome = withContext(Dispatchers.IO) {
                    val online = isNetworkConnected(app)
                    when (provider) {
                        UsageProviderId.DEEPSEEK -> {
                            val key = profileFor(provider)?.let { decryptOpt(it.encryptedKey) }.orEmpty()
                            if (key.isEmpty()) QuotaFetchOutcome(ProviderQuotaSnapshot.notConfigured(provider))
                            else if (!online) QuotaFetchOutcome(
                                ProviderQuotaSnapshot(
                                    provider = provider, status = QuotaStatus.ERROR, source = QuotaSource.OFFICIAL_API,
                                    lastUpdatedMs = nowMs, errorCode = "NETWORK", errorMessage = "当前无网络连接，已保留上次缓存", retryable = true,
                                ),
                                retryable = true, isNetworkIssue = true,
                            )
                            else usageQuotaClient.fetchDeepSeek(key, nowMs)
                        }
                        UsageProviderId.KIMI -> {
                            val prof = profileFor(provider)
                            val key = prof?.let { decryptOpt(it.encryptedKey) }.orEmpty()
                            val globalRegion = prof?.address?.contains("moonshot.ai", ignoreCase = true) == true
                            if (key.isEmpty()) QuotaFetchOutcome(ProviderQuotaSnapshot.notConfigured(provider))
                            else if (!online) QuotaFetchOutcome(
                                ProviderQuotaSnapshot(
                                    provider = provider, status = QuotaStatus.ERROR, source = QuotaSource.OFFICIAL_API,
                                    lastUpdatedMs = nowMs, errorCode = "NETWORK", errorMessage = "当前无网络连接，已保留上次缓存", retryable = true,
                                ),
                                retryable = true, isNetworkIssue = true,
                            )
                            else usageQuotaClient.fetchKimi(key, globalRegion, nowMs)
                        }
                        UsageProviderId.GLM -> {
                            val prof = profileFor(provider)
                            val stdKey = prof?.let { decryptOpt(it.encryptedKey) }.orEmpty()
                            val stdRegion = prof?.let { GlmQuotaRegion.fromAddress(it.address) } ?: GlmQuotaRegion.CN
                            val codingKey = decryptOpt(snap.option(USAGE_CRED_GLM_CODING_ENC_OPTION))
                            val codingRegion = GlmQuotaRegion.fromCode(snap.option(USAGE_CRED_GLM_CODING_REGION_OPTION))
                            if (stdKey.isEmpty() && codingKey.isEmpty()) QuotaFetchOutcome(ProviderQuotaSnapshot.notConfigured(provider))
                            else if (!online) QuotaFetchOutcome(
                                ProviderQuotaSnapshot(
                                    provider = provider, status = QuotaStatus.ERROR, source = QuotaSource.OFFICIAL_API,
                                    lastUpdatedMs = nowMs, errorCode = "NETWORK", errorMessage = "当前无网络连接，已保留上次缓存", retryable = true,
                                ),
                                retryable = true, isNetworkIssue = true,
                            )
                            else usageQuotaClient.fetchGlm(
                                standardKey = stdKey.takeIf { it.isNotEmpty() }?.let { stdRegion to it },
                                codingKey = codingKey.takeIf { it.isNotEmpty() }?.let { codingRegion to it },
                                nowMs = nowMs,
                            )
                        }
                        UsageProviderId.QWEN -> {
                            val apiKey = profileFor(provider)?.let { decryptOpt(it.encryptedKey) }.orEmpty()
                            val akId = decryptOpt(snap.option(USAGE_CRED_QWEN_AK_ID_ENC_OPTION))
                            val akSecret = decryptOpt(snap.option(USAGE_CRED_QWEN_AK_SECRET_ENC_OPTION))
                            if (apiKey.isEmpty() && akId.isEmpty() && akSecret.isEmpty()) {
                                QuotaFetchOutcome(ProviderQuotaSnapshot.notConfigured(provider))
                            } else if (!online && akId.isNotEmpty() && akSecret.isNotEmpty()) {
                                QuotaFetchOutcome(
                                    ProviderQuotaSnapshot(
                                        provider = provider, status = QuotaStatus.ERROR, source = QuotaSource.OFFICIAL_API,
                                        lastUpdatedMs = nowMs, errorCode = "NETWORK", errorMessage = "当前无网络连接，已保留上次缓存", retryable = true,
                                    ),
                                    retryable = true, isNetworkIssue = true,
                                )
                            } else {
                                usageQuotaClient.fetchQwen(apiKey, akId, akSecret, nowMs)
                            }
                        }
                        else -> QuotaFetchOutcome(ProviderQuotaSnapshot.notConfigured(provider))
                    }
                }

                val postedNotices = mutableListOf<QuotaAlertEvent>()
                var toastText: String? = null
                store.write {
                    val snapshotsMap = decodeQuotaSnapshots(readOption(USAGE_SNAPSHOTS_OPTION)).toMutableMap()
                    val monitorsMap = decodeQuotaMonitors(readOption(USAGE_MONITORS_OPTION)).toMutableMap()
                    val rules = decodeQuotaAlertRules(readOption(USAGE_RULES_OPTION))
                    val events = decodeQuotaAlertEvents(readOption(USAGE_EVENTS_OPTION)).toMutableList()
                    val previous = snapshotsMap[provider]

                    val finalSnapshot = when (outcome.snapshot.status) {
                        QuotaStatus.OK -> outcome.snapshot
                        QuotaStatus.ERROR, QuotaStatus.UNAUTHORIZED -> {
                            val hasCachedData = previous != null &&
                                (previous.monetaryBalances.isNotEmpty() || previous.quotaWindows.isNotEmpty())
                            if (hasCachedData) {
                                previous!!.copy(
                                    status = outcome.snapshot.status,
                                    source = QuotaSource.LOCAL_CACHE,
                                    errorCode = outcome.snapshot.errorCode,
                                    errorMessage = outcome.snapshot.errorMessage,
                                    retryable = outcome.retryable,
                                )
                            } else outcome.snapshot
                        }
                        QuotaStatus.WARNING, QuotaStatus.NOT_CONFIGURED -> outcome.snapshot
                    }

                    snapshotsMap[provider] = finalSnapshot
                    option(USAGE_SNAPSHOTS_OPTION, encodeQuotaSnapshots(snapshotsMap))

                    if (outcome.snapshot.status == QuotaStatus.OK) {
                        val histKey = USAGE_HISTORY_OPTION_PREFIX + provider.id
                        val existingHistory = decodeQuotaHistorySamples(readOption(histKey))
                        val updatedHistory = appendQuotaHistorySample(
                            existingHistory,
                            QuotaHistorySample(
                                recordedAtMs = nowMs,
                                balances = finalSnapshot.monetaryBalances,
                                windows = finalSnapshot.quotaWindows,
                            ),
                            nowMs = nowMs,
                        )
                        option(histKey, encodeQuotaHistorySamples(updatedHistory))

                        val fired = evaluateQuotaAlerts(rules, finalSnapshot, events, nowMs)
                        if (fired.isNotEmpty()) {
                            postedNotices += fired
                            events.addAll(0, fired)
                        }
                    }

                    val curMon = monitorsMap[provider] ?: QuotaMonitorState()
                    monitorsMap[provider] = when (outcome.snapshot.status) {
                        QuotaStatus.OK -> computeNextMonitorAfterSuccess(curMon, finalSnapshot.health(), nowMs)
                        QuotaStatus.NOT_CONFIGURED -> curMon.copy(consecutiveFailures = 0, paused = false, networkBackoff = false, nextRefreshMs = null)
                        else -> {
                            if (outcome.isNetworkIssue && curMon.enabled) {
                                tryBuildNetworkAlertEvent(provider, events, nowMs)?.let { netEv ->
                                    postedNotices += netEv
                                    events.add(0, netEv)
                                }
                            }
                            computeNextMonitorAfterFailure(curMon, outcome.retryable, outcome.retryAfterSecs, nowMs)
                        }
                    }
                    option(USAGE_MONITORS_OPTION, encodeQuotaMonitors(monitorsMap))
                    if (postedNotices.isNotEmpty()) {
                        option(USAGE_EVENTS_OPTION, encodeQuotaAlertEvents(events.take(USAGE_ALERT_EVENTS_MAX)))
                    }

                    toastText = if (!manual) null else when (outcome.snapshot.status) {
                        QuotaStatus.OK -> "查询完成，已更新 ${provider.displayName} 额度"
                        QuotaStatus.NOT_CONFIGURED -> "请先为 ${provider.displayName} 配置 API 凭据"
                        else -> finalSnapshot.errorMessage ?: "查询完成，请查看服务商状态"
                    }
                }

                postedNotices.forEach { ev -> reminderScheduler.post("quota:${ev.id}", ev.message) }
                toastText?.let(::notify)
            } finally {
                mutableRefreshingQuotas.value = mutableRefreshingQuotas.value - provider
            }
        }
    }

    internal fun setQuotaMonitor(provider: UsageProviderId, enabled: Boolean) = launch {
        if (!provider.supportsRemoteQuota) return@launch
        val nowMs = System.currentTimeMillis()
        store.write {
            val map = decodeQuotaMonitors(readOption(USAGE_MONITORS_OPTION)).toMutableMap()
            val cur = map[provider] ?: QuotaMonitorState()
            map[provider] = if (enabled) {
                cur.copy(enabled = true, paused = false, consecutiveFailures = 0, networkBackoff = false, nextRefreshMs = nowMs)
            } else {
                cur.copy(enabled = false, paused = false, networkBackoff = false, nextRefreshMs = null)
            }
            option(USAGE_MONITORS_OPTION, encodeQuotaMonitors(map))
        }
        notify(if (enabled) "已开启 ${provider.displayName} 自动监测" else "已关闭 ${provider.displayName} 自动监测")
        if (enabled) refreshQuotaProvider(provider, manual = false)
    }

    internal fun saveQuotaAlertRule(ruleId: String, threshold: Double, enabled: Boolean, onDone: (Boolean) -> Unit = {}) = launch {
        var ok = false
        try {
            val existing = decodeQuotaAlertRules(data.value?.option(USAGE_RULES_OPTION).orEmpty())
            val target = existing.firstOrNull { it.id == ruleId }
            if (target == null || !threshold.isFinite() || threshold < 0.0 || (target.isSubscriptionPercent && threshold > 100.0)) {
                notify("请输入有效的提醒阈值（百分比需在 0~100 之间）")
                return@launch
            }
            store.write {
                val latest = decodeQuotaAlertRules(readOption(USAGE_RULES_OPTION))
                val updated = latest.map { if (it.id == ruleId) it.copy(threshold = threshold, enabled = enabled) else it }
                option(USAGE_RULES_OPTION, encodeQuotaAlertRules(updated))
                ok = true
            }
            if (ok) notify("提醒规则已保存")
        } finally {
            onDone(ok)
        }
    }

    internal fun clearQuotaAlertEvents() = launch {
        store.write { delete("options", "key = ?", arrayOf(USAGE_EVENTS_OPTION)) }
        notify("已清空最近提醒记录")
    }

    internal fun saveGlmCodingCredential(region: String, secret: String, onDone: (Boolean) -> Unit = {}) = launch {
        var saved = false
        try {
            val clean = secret.trim()
            if (!isModelApiKey(clean)) {
                notify("Coding Plan Key 格式无效，请检查后重试")
                return@launch
            }
            val enc = withContext(Dispatchers.IO) { KeyVault.encrypt(clean) }
            val reg = GlmQuotaRegion.fromCode(region).code
            store.write {
                option(USAGE_CRED_GLM_CODING_ENC_OPTION, enc)
                option(USAGE_CRED_GLM_CODING_REGION_OPTION, reg)
                saved = true
            }
            notify("GLM Coding Plan 凭据已加密保存")
        } finally {
            onDone(saved)
        }
    }

    internal fun clearGlmCodingCredential(onDone: (Boolean) -> Unit = {}) = launch {
        store.write {
            delete("options", "key IN (?, ?)", arrayOf(USAGE_CRED_GLM_CODING_ENC_OPTION, USAGE_CRED_GLM_CODING_REGION_OPTION))
        }
        notify("已删除 GLM Coding Plan 凭据")
        onDone(true)
    }

    internal fun saveQwenBillingCredential(accessKeyId: String, accessKeySecret: String, onDone: (Boolean) -> Unit = {}) = launch {
        var saved = false
        try {
            val cleanId = accessKeyId.trim()
            val cleanSecret = accessKeySecret.trim()
            if (cleanId.length < 6 || cleanSecret.length < 6 || cleanId.any(Char::isWhitespace) || cleanSecret.any(Char::isWhitespace)) {
                notify("请输入成对的有效阿里云 AccessKey ID 与 Secret")
                return@launch
            }
            val (encId, encSecret) = withContext(Dispatchers.IO) {
                KeyVault.encrypt(cleanId) to KeyVault.encrypt(cleanSecret)
            }
            store.write {
                option(USAGE_CRED_QWEN_AK_ID_ENC_OPTION, encId)
                option(USAGE_CRED_QWEN_AK_SECRET_ENC_OPTION, encSecret)
                saved = true
            }
            notify("阿里云账单 AccessKey 已加密保存")
        } finally {
            onDone(saved)
        }
    }

    internal fun clearQwenBillingCredential(onDone: (Boolean) -> Unit = {}) = launch {
        store.write {
            delete("options", "key IN (?, ?)", arrayOf(USAGE_CRED_QWEN_AK_ID_ENC_OPTION, USAGE_CRED_QWEN_AK_SECRET_ENC_OPTION))
        }
        notify("已删除阿里云账单 AccessKey")
        onDone(true)
    }

    internal fun resetBackupRestore() {
        if (!mutableBackupRestore.value.busy) mutableBackupRestore.value = BackupRestoreState.Idle
    }

    internal fun previewBackup(uri: Uri) {
        if (mutableBackupRestore.value.busy) return
        mutableBackupRestore.value = BackupRestoreState.Reading
        launch {
            try {
                val records = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    checkNotNull(resolver.openInputStream(uri)).use(::readBackup)
                }
                mutableBackupRestore.value = BackupRestoreState.Preview(store.reviewBackup(records))
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (error: BackupFormatException) {
                mutableBackupRestore.value = BackupRestoreState.Failed(error.message.orEmpty())
            } catch (_: Exception) {
                mutableBackupRestore.value = BackupRestoreState.Failed("无法读取这个文件，请重新选择时弦 Android 的 JSON 备份。")
            }
        }
    }

    internal fun confirmBackupRestore() {
        val preview = mutableBackupRestore.value as? BackupRestoreState.Preview ?: return
        val review = preview.review
        if (review.count(RestoreStatus.ADD) == 0) return
        mutableBackupRestore.value = BackupRestoreState.Writing
        launch {
            try {
                val latest = store.restoreBackup(review)
                mutableBackupRestore.value = if (latest.rows != review.rows) {
                    BackupRestoreState.Preview(latest, "预览后本机记录发生了变化，请重新核对。")
                } else {
                    BackupRestoreState.Done(latest.count(RestoreStatus.ADD))
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                mutableBackupRestore.value = BackupRestoreState.Preview(review, "恢复没有完成，未提交这批记录。可以重试。")
            }
        }
    }

    private suspend fun endpoint(profile: ModelProfile): ModelEndpoint? = withContext(Dispatchers.IO) {
        val url = ModelEndpoint.url(profile.address) ?: return@withContext null
        val secret = runCatching { KeyVault.decrypt(profile.encryptedKey) }.getOrNull().orEmpty()
        if (isModelApiKey(secret)) ModelEndpoint(url, profile.model, secret, profile.reasoningEffort) else null
    }

    private fun launch(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (canceled: CancellationException) { throw canceled } catch (_: Exception) {
            notify("本机操作未完成，请重试。")
        }
    }
}

private fun usage(profile: ModelProfile, operation: String, reply: ModelResult.Reply): Entry {
    val provider = resolveUsageProviderId(profile.address, profile.name, profile.model)
    val host = runCatching { java.net.URI(profile.address).host }.getOrNull().orEmpty()
    val total = reply.reportedTokens ?: if (reply.promptTokens != null || reply.completionTokens != null) {
        (reply.promptTokens ?: 0L) + (reply.completionTokens ?: 0L)
    } else null
    val hasTokens = total != null || reply.promptTokens != null || reply.completionTokens != null
    val meta = encodeUsageMeta(
        UsageEntryMeta(
            promptTokens = reply.promptTokens,
            completionTokens = reply.completionTokens,
            totalTokens = total,
            latencyMs = reply.latencyMs,
            providerId = provider.id,
            reasoningEffort = profile.reasoningEffort,
            host = host,
        ),
    )
    return Entry(
        kind = Kind.USAGE,
        title = profile.model,
        body = operation,
        tag = profile.name,
        day = LocalDate.now().toString(),
        parent = profile.id,
        amount = total ?: 0L,
        flag = hasTokens,
        reminder = meta,
    )
}

private val ArtifactExportFormat.exportStateKey: String get() = "chat_artifact_export.$name"

fun taskTransitions(status: TaskStatus) = when (status) {
    TaskStatus.OPEN -> listOf(TaskStatus.RUNNING, TaskStatus.DONE, TaskStatus.CANCELED)
    TaskStatus.RUNNING -> listOf(TaskStatus.PAUSED, TaskStatus.DONE, TaskStatus.CANCELED)
    TaskStatus.PAUSED -> listOf(TaskStatus.RUNNING, TaskStatus.DONE, TaskStatus.CANCELED)
    TaskStatus.DONE, TaskStatus.CANCELED -> listOf(TaskStatus.OPEN)
}

private fun audit(item: Entry, title: String, details: String = "") = Entry(
    Kind.AUDIT, title, details, tag = item.kind.name, parent = item.id,
)

private fun android.database.sqlite.SQLiteDatabase.clearChatDraft(session: String) =
    clearChatOptions(chatDraftKeys(session))

private fun android.database.sqlite.SQLiteDatabase.clearChatOptions(keys: List<String>) {
    delete("options", "key IN (${keys.joinToString { "?" }})", keys.toTypedArray())
}

private fun encodeImageToDataUrl(
    resolver: android.content.ContentResolver,
    uri: Uri,
    maxBytes: Int = CHAT_REMOTE_IMAGE_MAX_BYTES,
): String {
    val bitmap = decodeChatImage(resolver, uri, CHAT_REMOTE_IMAGE_MAX_DIM, software = true)
    return try {
        val qualities = listOf(85, 72, 58, 45, 32)
        var encoded: ByteArray? = null
        for (q in qualities) {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, q, out)
            val bytes = out.toByteArray()
            if (bytes.size <= maxBytes) {
                encoded = bytes
                break
            }
        }
        val payload = encoded ?: error("图片压缩后仍超过 ${formatByteSize(maxBytes.toLong())} 上限，请换用更小的图片。")
        "data:image/jpeg;base64,${Base64.encodeToString(payload, Base64.NO_WRAP)}"
    } finally {
        bitmap.recycle()
    }
}
