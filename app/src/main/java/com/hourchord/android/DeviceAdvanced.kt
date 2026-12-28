package com.hourchord.android

import android.Manifest
import android.app.AppOpsManager
import android.app.Notification
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class CapturedNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postTime: Long,
    val clearable: Boolean,
)

internal class NotificationBuffer(private val capacity: Int = 200) {
    private val items = ArrayList<CapturedNotification>()

    fun upsert(item: CapturedNotification) {
        val normalized = item.copy(
            title = item.title.trim().take(120),
            text = item.text.trim().take(200),
        )
        items.removeAll { it.key == normalized.key }
        items.add(0, normalized)
        items.sortByDescending { it.postTime }
        if (items.size > capacity) {
            items.subList(capacity, items.size).clear()
        }
    }

    fun remove(key: String) {
        items.removeAll { it.key == key }
    }

    fun clear() {
        items.clear()
    }

    fun snapshot(): List<CapturedNotification> = items.toList()
}

internal object NotificationStore {
    private val lock = Any()
    private val buffer = NotificationBuffer(capacity = 200)
    @Volatile
    var collecting: Boolean = false
    private val mutableNotifications = MutableStateFlow<List<CapturedNotification>>(emptyList())
    val notifications: StateFlow<List<CapturedNotification>> = mutableNotifications.asStateFlow()
    private val mutablePreviews = MutableStateFlow<Map<String, String>>(emptyMap())
    val previews = mutablePreviews.asStateFlow()

    fun preview(message: Entry) = synchronized(lock) {
        if (collecting) {
            mutablePreviews.value = mutablePreviews.value.entries.toList().takeLast(4)
                .associate { it.key to it.value } + (message.id to message.body)
        }
    }

    fun clearPreviews() = synchronized(lock) { mutablePreviews.value = emptyMap() }

    fun upsert(item: CapturedNotification) {
        synchronized(lock) {
            if (!collecting) return
            buffer.upsert(item)
            mutableNotifications.value = buffer.snapshot()
        }
    }

    fun replaceAll(items: List<CapturedNotification>) {
        synchronized(lock) {
            buffer.clear()
            if (collecting) {
                items.sortedBy { it.postTime }.forEach { buffer.upsert(it) }
            }
            mutableNotifications.value = buffer.snapshot()
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            clearPreviews()
            buffer.remove(key)
            mutableNotifications.value = buffer.snapshot()
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            clearPreviews()
            mutableNotifications.value = emptyList()
        }
    }
}

class HourchordNotificationListener : NotificationListenerService() {
    companion object {
        @Volatile
        internal var instance: HourchordNotificationListener? = null
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        if (NotificationStore.collecting) {
            reseed()
        }
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
            NotificationStore.clear()
            SocialMessageStore.clear()
        }
        super.onListenerDisconnected()
    }

    internal fun reseed() {
        if (!NotificationStore.collecting) {
            NotificationStore.clear()
            SocialMessageStore.clear()
            return
        }
        val active = runCatching { activeNotifications }.getOrNull().orEmpty().filter { it.packageName != packageName }
        val parsed = active.mapNotNull { sbn -> toCaptured(sbn) }
        NotificationStore.replaceAll(parsed)
        SocialMessageStore.replaceAll(
            active.mapNotNull { sbn ->
                SocialNotificationParser.fromSbn(sbn, resolveAppLabel(this, sbn.packageName))
            },
        )
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        if (!NotificationStore.collecting) return
        toCaptured(sbn)?.let(NotificationStore::upsert) ?: NotificationStore.remove(sbn.key)
        SocialNotificationParser.fromSbn(sbn, resolveAppLabel(this, sbn.packageName))
            ?.let(SocialMessageStore::upsert) ?: SocialMessageStore.remove(sbn.key)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        NotificationStore.remove(sbn.key)
        SocialMessageStore.remove(sbn.key)
    }

    internal fun clearOne(key: String): Result<Unit> = runCatching {
        cancelNotification(key)
        NotificationStore.remove(key)
        SocialMessageStore.remove(key)
    }

    internal fun clearAll(): Result<Unit> = runCatching {
        cancelAllNotifications()
        NotificationStore.clear()
        SocialMessageStore.clear()
    }

    internal fun mediaControllers(): List<MediaController> = runCatching {
        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return emptyList()
        manager.getActiveSessions(ComponentName(this, HourchordNotificationListener::class.java))
    }.getOrDefault(emptyList())

    private fun toCaptured(sbn: StatusBarNotification): CapturedNotification? {
        if (sbn.packageName == packageName) return null
        val extras = sbn.notification?.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val body = bigText.ifBlank { text }
        if (title.isBlank() && body.isBlank()) return null
        val appLabel = resolveAppLabel(this, sbn.packageName)
        return CapturedNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            title = maskVerificationCodes(title.ifBlank { appLabel }),
            text = maskVerificationCodes(body),
            postTime = sbn.postTime,
            clearable = sbn.isClearable,
        )
    }
}

internal data class MediaSessionInfo(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
)

enum class DeviceMediaAction { PLAY, PAUSE, NEXT, PREVIOUS }

internal object NotificationListenerAccess {

    fun granted(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    fun settingsIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
                putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(context, HourchordNotificationListener::class.java).flattenToString(),
                )
            }
            if (detail.resolveActivity(context.packageManager) != null) return detail
        }
        return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }

    fun setCollecting(enabled: Boolean) {
        if (enabled == NotificationStore.collecting) return
        NotificationStore.collecting = enabled
        if (!enabled) {
            NotificationStore.clear()
            SocialMessageStore.clear()
        } else {
            HourchordNotificationListener.instance?.reseed()
        }
    }

    fun clearOne(
        context: Context,
        key: String,
        snapshot: Snapshot? = null,
    ): Result<Unit> {
        context.requireDevicePermission(PERM_KEY_NOTIFICATION_LISTENER, "通知监听与媒体控制", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        val listener = HourchordNotificationListener.instance
            ?: return Result.failure(IllegalStateException("通知监听服务尚未连接，请在系统设置中重新开启后再试"))
        return listener.clearOne(key)
    }

    fun clearAll(
        context: Context,
        snapshot: Snapshot? = null,
    ): Result<Unit> {
        context.requireDevicePermission(PERM_KEY_NOTIFICATION_LISTENER, "通知监听与媒体控制", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        val listener = HourchordNotificationListener.instance
            ?: return Result.failure(IllegalStateException("通知监听服务尚未连接，请在系统设置中重新开启后再试"))
        return listener.clearAll()
    }

    private fun activeControllers(context: Context): List<MediaController> {
        HourchordNotificationListener.instance?.mediaControllers()?.let { if (it.isNotEmpty()) return it }
        return runCatching {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return emptyList()
            manager.getActiveSessions(ComponentName(context, HourchordNotificationListener::class.java))
        }.getOrDefault(emptyList())
    }

    fun mediaSessions(
        context: Context,
        snapshot: Snapshot? = null,
    ): List<MediaSessionInfo> {
        if (!context.isDevicePermissionEnabled(PERM_KEY_NOTIFICATION_LISTENER, granted(context), snapshot)) {
            return emptyList()
        }
        return activeControllers(context).map { controller ->
            val meta = controller.metadata
            val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: "正在播放媒体"
            val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: ""
            val state = controller.playbackState?.state
            val playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
            MediaSessionInfo(
                packageName = controller.packageName,
                appLabel = resolveAppLabel(context, controller.packageName),
                title = title,
                artist = artist,
                isPlaying = playing,
            )
        }
    }

    fun controlMedia(
        context: Context,
        pkg: String? = null,
        action: DeviceMediaAction,
        snapshot: Snapshot? = null,
    ): Result<String> {
        context.requireDevicePermission(PERM_KEY_NOTIFICATION_LISTENER, "通知监听与媒体控制", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        val controllers = activeControllers(context)
        if (controllers.isEmpty()) {
            return Result.failure(IllegalStateException("当前没有检测到正在活动的媒体会话"))
        }
        val target = (pkg?.let { p -> controllers.firstOrNull { it.packageName == p } }
            ?: controllers.firstOrNull {
                val st = it.playbackState?.state
                st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
            }
            ?: controllers.first())
        val controls = target.transportControls
        when (action) {
            DeviceMediaAction.PLAY -> controls.play()
            DeviceMediaAction.PAUSE -> controls.pause()
            DeviceMediaAction.NEXT -> controls.skipToNext()
            DeviceMediaAction.PREVIOUS -> controls.skipToPrevious()
        }
        val label = resolveAppLabel(context, target.packageName)
        val verb = when (action) {
            DeviceMediaAction.PLAY -> "继续播放"
            DeviceMediaAction.PAUSE -> "暂停"
            DeviceMediaAction.NEXT -> "下一首"
            DeviceMediaAction.PREVIOUS -> "上一首"
        }
        return Result.success("已向「$label」发送$verb 指令。")
    }
}

internal data class UsageEventLite(
    val packageName: String,
    val eventType: Int,
    val timeStamp: Long,
)

internal data class UsageRawSession(
    val packageName: String,
    val startMillis: Long,
    val endMillis: Long,
)

internal data class UsageAggregateResult(
    val totalMs: Long,
    val byPackageMs: Map<String, Long>,
    val sessions: List<UsageRawSession>,
)

internal data class AppUsage(
    val packageName: String,
    val appLabel: String,
    val durationMs: Long,
)

internal data class UsageSession(
    val packageName: String,
    val appLabel: String,
    val startMillis: Long,
    val endMillis: Long,
)

internal data class UsageSummary(
    val totalMs: Long,
    val topApps: List<AppUsage>,
    val sessions: List<UsageSession>,
)

internal fun aggregateForegroundSessions(
    events: List<UsageEventLite>,
    windowEnd: Long,
): UsageAggregateResult {
    val activeStarts = HashMap<String, Long>()
    val byPackage = HashMap<String, Long>()
    val sessions = ArrayList<UsageRawSession>()
    events.sortedBy { it.timeStamp }.forEach { ev ->
        when (ev.eventType) {
            1 -> { // ACTIVITY_RESUMED / MOVE_TO_FOREGROUND
                if (!activeStarts.containsKey(ev.packageName)) {
                    activeStarts[ev.packageName] = ev.timeStamp
                }
            }
            2 -> { // ACTIVITY_PAUSED / MOVE_TO_BACKGROUND
                val start = activeStarts.remove(ev.packageName)
                if (start != null && ev.timeStamp > start) {
                    val dur = ev.timeStamp - start
                    byPackage[ev.packageName] = (byPackage[ev.packageName] ?: 0L) + dur
                    sessions += UsageRawSession(ev.packageName, start, ev.timeStamp)
                }
            }
        }
    }
    activeStarts.forEach { (pkg, start) ->
        if (windowEnd > start) {
            val dur = windowEnd - start
            byPackage[pkg] = (byPackage[pkg] ?: 0L) + dur
            sessions += UsageRawSession(pkg, start, windowEnd)
        }
    }
    val total = byPackage.values.sum()
    return UsageAggregateResult(
        totalMs = total,
        byPackageMs = byPackage,
        sessions = sessions.sortedByDescending { it.startMillis },
    )
}

internal object UsageStatsAccess {
    fun granted(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val uid = Process.myUid()
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, uid, context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, uid, context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun settingsIntent(context: Context): Intent {
        val pkgIntent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        return if (pkgIntent.resolveActivity(context.packageManager) != null) pkgIntent
        else Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
    }

    fun todaySummary(
        context: Context,
        days: Int = 1,
        snapshot: Snapshot? = null,
    ): Result<UsageSummary> {
        context.requireDevicePermission(PERM_KEY_USAGE_STATS, "应用使用统计", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: error("当前设备不支持使用情况统计")
            val safeDays = days.coerceIn(1, 30)
            val now = System.currentTimeMillis()
            val start = LocalDate.now()
                .minusDays((safeDays - 1).toLong())
                .atStartOfDay(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
            val rawEvents = ArrayList<UsageEventLite>()
            val queryEvents = usm.queryEvents(start, now)
            val event = UsageEvents.Event()
            while (queryEvents != null && queryEvents.hasNextEvent()) {
                queryEvents.getNextEvent(event)
                if (event.eventType == 1 || event.eventType == 2) {
                    val pkg = event.packageName ?: continue
                    rawEvents += UsageEventLite(pkg, event.eventType, event.timeStamp)
                }
            }
            val aggregated = aggregateForegroundSessions(rawEvents, now)
            val labelCache = HashMap<String, String>()
            fun label(pkg: String): String = labelCache.getOrPut(pkg) { resolveAppLabel(context, pkg) }

            val topApps = aggregated.byPackageMs.entries
                .sortedByDescending { it.value }
                .take(15)
                .map { (pkg, ms) -> AppUsage(pkg, label(pkg), ms) }
            val sessions = aggregated.sessions
                .take(30)
                .map { UsageSession(it.packageName, label(it.packageName), it.startMillis, it.endMillis) }
            UsageSummary(
                totalMs = aggregated.totalMs,
                topApps = topApps,
                sessions = sessions,
            )
        }
    }
}

internal object SharedStorageAccess {
    private val previewExtensions = setOf(
        "txt", "md", "markdown", "log", "json", "csv", "xml",
        "yaml", "yml", "ini", "conf", "properties", "kt", "java", "py", "js", "ts",
    )

    fun granted(context: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        context.hasRuntimePermission(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun settingsIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appManage = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            if (appManage.resolveActivity(context.packageManager) != null) return appManage
            val allManage = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            if (allManage.resolveActivity(context.packageManager) != null) return allManage
        }
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
    }

    fun rootDirectory(): File = Environment.getExternalStorageDirectory()

    fun isTextPreviewSupported(file: File): Boolean =
        file.isFile && file.extension.lowercase() in previewExtensions

    fun list(
        context: Context,
        dir: File,
        snapshot: Snapshot? = null,
    ): Result<List<File>> {
        context.requireDevicePermission(PERM_KEY_MANAGE_STORAGE, "所有文件访问", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val children = dir.listFiles()?.toList().orEmpty()
            children.sortedWith(
                compareByDescending<File> { it.isDirectory }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            )
        }
    }

    fun search(
        context: Context,
        root: File = rootDirectory(),
        query: String,
        maxDepth: Int = 6,
        maxResults: Int = 200,
        snapshot: Snapshot? = null,
    ): Result<List<File>> {
        context.requireDevicePermission(PERM_KEY_MANAGE_STORAGE, "所有文件访问", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        val clean = query.trim()
        if (clean.isEmpty()) return list(context, root, snapshot)
        return runCatching {
            val hits = ArrayList<File>()
            val rootPath = root.absolutePath.trimEnd(File.separatorChar)
            fun walk(dir: File, depth: Int) {
                if (hits.size >= maxResults || depth > maxDepth) return
                val children = dir.listFiles() ?: return
                for (child in children) {
                    if (hits.size >= maxResults) break
                    val name = child.name
                    if (name.startsWith(".")) continue
                    if (child.isDirectory) {
                        val rel = child.absolutePath.removePrefix(rootPath).trimStart(File.separatorChar).replace('\\', '/')
                        if (rel.equals("Android/data", ignoreCase = true) ||
                            rel.equals("Android/obb", ignoreCase = true)
                        ) {
                            continue
                        }
                    }
                    if (name.contains(clean, ignoreCase = true)) {
                        hits += child
                    }
                    if (child.isDirectory && depth < maxDepth) {
                        walk(child, depth + 1)
                    }
                }
            }
            walk(root, 0)
            hits.sortedWith(
                compareByDescending<File> { it.isDirectory }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            )
        }
    }

    fun readTextPreview(
        context: Context,
        file: File,
        maxBytes: Int = 256 * 1024,
        snapshot: Snapshot? = null,
    ): Result<String> {
        context.requireDevicePermission(PERM_KEY_MANAGE_STORAGE, "所有文件访问", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        if (!isTextPreviewSupported(file)) {
            return Result.failure(IllegalArgumentException("仅支持预览常见纯文本文件"))
        }
        return runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(maxBytes)
                var total = 0
                while (total < maxBytes) {
                    val read = input.read(buf, total, maxBytes - total)
                    if (read <= 0) break
                    total += read
                }
                val text = String(buf, 0, total, Charsets.UTF_8)
                if (file.length() > maxBytes) "$text\n\n（已截断，仅展示前 ${maxBytes / 1024} KB）" else text
            }
        }
    }
}

internal object OverlayAccess {
    fun granted(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
}

internal object InstallPackagesAccess {
    fun granted(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    fun installFromUri(
        context: Context,
        uri: Uri,
        snapshot: Snapshot? = null,
    ): Result<Unit> {
        context.requireDevicePermission(PERM_KEY_INSTALL_PACKAGES, "应用安装权限", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

internal fun resolveAppLabel(context: Context, packageName: String): String = runCatching {
    val pm = context.packageManager
    val info = pm.getApplicationInfo(packageName, 0)
    pm.getApplicationLabel(info).toString().ifBlank { packageName }
}.getOrDefault(packageName)

internal fun formatDurationCompact(ms: Long): String {
    val totalMinutes = (ms / 60_000L).coerceAtLeast(0L)
    if (totalMinutes == 0L) return "${(ms / 1000L).coerceAtLeast(0L)} 秒"
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0 && minutes > 0 -> "${hours} 小时 ${minutes} 分钟"
        hours > 0 -> "${hours} 小时"
        else -> "${minutes} 分钟"
    }
}
