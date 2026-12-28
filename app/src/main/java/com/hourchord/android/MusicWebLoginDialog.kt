package com.hourchord.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.annotation.SuppressLint
import android.os.SystemClock
import android.webkit.WebStorage
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.ViewParent
import android.view.Window
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * 三平台官方无痕登录配置与严格域名白名单（对齐第 7.7.1 节通道 1）。
 */
internal object MusicWebLoginConfig {
    const val TIMEOUT_SECONDS = 300

    fun startUrl(platform: MusicPlatform): String = when (platform) {
        MusicPlatform.NETEASE -> "https://music.163.com/#/login"
        MusicPlatform.QQMUSIC -> "https://y.qq.com/n/ryqq/profile"
        MusicPlatform.KUGOU ->
            "https://login-user.kugou.com/login/?appid=1014&ref=https://www.kugou.com/reg/web/&redirect_uri=https://staticssl.kugou.com/common/html/login/regok.html&callback=UsLoginCallback"
    }

    fun cookieProbeUrls(platform: MusicPlatform): List<String> = when (platform) {
        MusicPlatform.NETEASE -> listOf("https://music.163.com/", "https://reg.163.com/")
        MusicPlatform.QQMUSIC -> listOf("https://y.qq.com/", "https://u.y.qq.com/", "https://c.y.qq.com/", "https://qq.com/")
        MusicPlatform.KUGOU -> listOf("https://www.kugou.com/", "https://login-user.kugou.com/", "https://kugou.com/")
    }

    fun isAllowedNavigationHost(platform: MusicPlatform, host: String): Boolean {
        val h = host.trim().lowercase()
        if (h.isEmpty()) return false
        return when (platform) {
            MusicPlatform.NETEASE -> h == "music.163.com" || h.endsWith(".music.163.com") ||
                h == "reg.163.com" || h == "passport.163.com" || h == "dl.reg.163.com"
            MusicPlatform.QQMUSIC -> h == "y.qq.com" || h.endsWith(".y.qq.com") ||
                h == "graph.qq.com" || h == "xui.ptlogin2.qq.com" ||
                h == "ssl.ptlogin2.qq.com" || h == "ptlogin2.qq.com" ||
                h == "open.weixin.qq.com" || h == "login.weixin.qq.com" || h == "qq.com"
            MusicPlatform.KUGOU -> h == "kugou.com" || h.endsWith(".kugou.com")
        }
    }

    fun isTencentLoginOrigin(url: String?): Boolean {
        val host = runCatching { android.net.Uri.parse(url.orEmpty()).host.orEmpty().lowercase() }.getOrDefault("")
        return host == "y.qq.com" || host == "graph.qq.com" ||
            host == "xui.ptlogin2.qq.com" || host == "ssl.ptlogin2.qq.com" || host == "ptlogin2.qq.com"
    }
}

@Composable
private fun rememberGalleryWrite(onDenied: () -> Unit): (() -> Unit) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showConsent by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending
        pending = null
        if (granted) action?.invoke() else onDenied()
    }
    if (showConsent) {
        PermissionModalDialog(
            spec = AppPermissionModals.galleryStorageWrite(),
            onConfirm = {
                showConsent = false
                launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            },
            onDismiss = {
                showConsent = false
                pending = null
                onDenied()
            },
        )
    }
    return { action ->
        if (Build.VERSION.SDK_INT > 28 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else if (pending == null) {
            pending = action
            showConsent = true
        }
    }
}

@Composable
private fun rememberLoginChecks(): Channel<Unit> {
    val requests = remember { Channel<Unit>(Channel.CONFLATED) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) requests.trySend(Unit)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return requests
}

private suspend fun copyWebViewFrame(view: WebView, window: Window?): Bitmap? {
    if (window == null || !view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return null
    val position = IntArray(2)
    view.getLocationInWindow(position)
    val rect = Rect(position[0], position[1], position[0] + view.width, position[1] + view.height)
    if (!rect.intersect(0, 0, window.decorView.width, window.decorView.height)) return null
    return suspendCancellableCoroutine { reply ->
        val bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(window, rect, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    reply.resume(bitmap) { _, unusedBitmap, _ -> unusedBitmap?.recycle() }
                } else {
                    bitmap.recycle()
                    reply.resume(null)
                }
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            reply.resume(null)
        }
    }
}

private suspend fun readVisibleWebQrs(view: WebView, window: Window?): List<String> {
    suspend fun decodeFrame(frame: Bitmap): List<String> = try {
        withContext(Dispatchers.Default) { MusicQrCodec.decodePageQrs(frame) }
    } finally {
        frame.recycle()
    }

    val composited = copyWebViewFrame(view, window)?.let { decodeFrame(it) }.orEmpty()
    if (composited.isNotEmpty() || !view.isAttachedToWindow) return composited
    val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    try {
        view.draw(Canvas(frame))
    } catch (err: Exception) {
        frame.recycle()
        throw err
    }
    return decodeFrame(frame)
}

/**
 * 通道 1 — 应用内无痕官方 WebView 登录弹窗：
 * - 桌面 Chrome UA + 双指缩放 + 严格域白名单；
 * - 300 秒超时倒计时；成功抓到最小合法 Cookie 后立即清空 CookieManager/缓存并销毁 WebView；
 * - 顶栏提供「保存当前二维码并打开官方 App」解决单手机扫码痛点。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun MusicWebLoginDialog(
    platform: MusicPlatform,
    account: MusicAccountRecord?,
    onCapturedCookie: (String, (Boolean) -> Unit) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val palette = MusicBrandPalette.forPlatform(platform)

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var remainSec by remember(platform) { mutableIntStateOf(MusicWebLoginConfig.TIMEOUT_SECONDS) }
    var statusTip by remember(platform) { mutableStateOf("正在打开${platform.label}官方登录页…") }
    var ready by remember(platform) { mutableStateOf(false) }
    var captured by remember(platform) { mutableStateOf(false) }
    var verified by remember(platform) { mutableStateOf<Boolean?>(null) }
    var savingQr by remember(platform) { mutableStateOf(false) }
    var qrChoices by remember(platform) { mutableStateOf<List<String>>(emptyList()) }
    var qrLaunch by remember(platform) { mutableStateOf<Pair<String?, String>?>(null) }
    var pageLoadFailed by remember(platform) { mutableStateOf(false) }
    var awaitingScan by remember(platform) { mutableStateOf(false) }
    var checking by remember(platform) { mutableStateOf(false) }
    val checks = rememberLoginChecks()

    val hasNetease = remember { MusicOfficialApps.isInstalled(context, MusicOfficialApps.PKG_NETEASE) }
    val hasQq = remember { MusicOfficialApps.isInstalled(context, MusicOfficialApps.PKG_QQ) }
    val hasWechat = remember { MusicOfficialApps.isInstalled(context, MusicOfficialApps.PKG_WECHAT) }
    val hasKugou = remember { MusicOfficialApps.isInstalled(context, MusicOfficialApps.PKG_KUGOU) }

    fun cleanupWebView() {
        webViewRef?.let { wv ->
            runCatching {
                wv.stopLoading()
                wv.clearHistory()
                wv.clearCache(true)
                wv.clearFormData()
                (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                wv.destroy()
            }
        }
        webViewRef = null
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
    }

    DisposableEffect(platform) {
        var active = true
        WebStorage.getInstance().deleteAllData()
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.removeAllCookies { if (active) ready = true }
        onDispose {
            active = false
            cleanupWebView()
        }
    }

    LaunchedEffect(platform) {
        val deadline = SystemClock.elapsedRealtime() + MusicWebLoginConfig.TIMEOUT_SECONDS * 1000L
        var candidate: String? = null
        var candidateSince = 0L
        while (isActive && !captured && remainSec > 0) {
            withTimeoutOrNull(1000L) { checks.receive() }
            remainSec = ((deadline - SystemClock.elapsedRealtime() + 999) / 1000).toInt().coerceAtLeast(0)
            if (remainSec == 0 || !ready) continue
            val cm = CookieManager.getInstance()
            val mergedRaw = MusicWebLoginConfig.cookieProbeUrls(platform)
                .mapNotNull { cm.getCookie(it) }
                .joinToString("; ")
            val normalized = if (platform == MusicPlatform.QQMUSIC) {
                MusicAccountPolicy.extractQqWebLoginCookie(mergedRaw).getOrNull()
            } else {
                MusicAccountPolicy.normalizeCookie(platform, mergedRaw).getOrNull()
            }
            if (checking) {
                checking = false
                if (normalized == null) statusTip = "尚未收到登录确认，请在官方页面或 App 完成授权。"
            }
            val now = SystemClock.elapsedRealtime()
            if (normalized != candidate) {
                candidate = normalized
                candidateSince = now
            }
            // 给官方页面时间补齐帐号选择后写入的续期字段。
            if (normalized == null || (now - candidateSince < 2_000L && remainSec > 1)) continue
            captured = true
            qrChoices = emptyList()
            statusTip = "已收到登录确认，正在验证${platform.label}账号…"
            cleanupWebView()
            onCapturedCookie(normalized) { ok ->
                verified = ok
                statusTip = if (ok) "${platform.label}登录成功，账号已连接"
                else "暂未完成账号验证。请重试，或返回账号管理查看状态。"
            }
        }
        if (!captured && remainSec <= 0) {
            cleanupWebView()
            qrChoices = emptyList()
            statusTip = "登录等待超时，请关闭后重试"
        }
    }

    val withGalleryWrite = rememberGalleryWrite { statusTip = "保存二维码到相册需要存储权限" }

    suspend fun saveQrAndOpenApp(content: String, targetPkg: String?, appLabel: String) {
        val saved = withContext(Dispatchers.IO) {
            val qr = MusicQrCodec.encodeQrBitmap(content, 640)
                ?: return@withContext Result.failure(IllegalStateException("无法生成二维码图片"))
            try {
                MusicOfficialApps.saveQrBitmapToGallery(context, qr, "hourchord_${platform.code}_qr")
            } finally {
                qr.recycle()
            }
        }
        if (captured || remainSec == 0) return
        saved.onSuccess {
            awaitingScan = true
            val opened = targetPkg != null && MusicOfficialApps.launchApp(context, targetPkg)
            statusTip = when {
                opened -> "二维码已保存。请在 $appLabel 扫一扫中选相册图片，确认后回到时弦。"
                targetPkg != null -> "二维码已保存。请手动打开 $appLabel 扫码并确认。"
                else -> "二维码已保存。请用对应 App 选取相册图片扫码并确认。"
            }
        }.onFailure {
            statusTip = "保存二维码失败，请检查相册写入权限后重试"
        }
    }

    fun captureAndOpenApp(window: Window?, targetPkg: String?, appLabel: String) {
        if (savingQr || captured || remainSec == 0) return
        val webView = webViewRef
        if (webView == null || webView.width <= 0 || webView.height <= 0) {
            statusTip = "请等页面显示二维码后再保存"
            return
        }
        savingQr = true
        statusTip = "正在识别页面二维码…"
        scope.launch {
            try {
                val codes = readVisibleWebQrs(webView, window)
                if (captured || remainSec == 0) return@launch
                when (codes.size) {
                    0 -> statusTip = "未识别到二维码。请先显示完整二维码，或双指放大后重试。"
                    1 -> saveQrAndOpenApp(codes.single(), targetPkg, appLabel)
                    else -> {
                        qrLaunch = targetPkg to appLabel
                        qrChoices = codes.take(4)
                        statusTip = "页面上有多个二维码，请选择当前登录使用的二维码"
                    }
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                if (!captured && remainSec > 0) statusTip = "暂时无法读取页面，请等二维码显示后重试"
            } finally {
                savingQr = false
            }
        }
    }

    if (captured || remainSec <= 0) {
        MusicLoginResultDialog(platform, account, if (captured) verified else false, statusTip, onRetry, onDismiss)
        return
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val localView = LocalView.current
        val window = remember(localView) {
            generateSequence<ViewParent>(localView.parent) { it.parent }
                .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
        }
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 22.dp),
            shape = RoundedCornerShape(22.dp),
            color = colors.surface,
            shadowElevation = 14.dp,
        ) {
            Column(Modifier.fillMaxSize()) {
                // 顶部栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MusicPlatformIcon(platform = platform, size = 24.dp)
                    Column(Modifier.weight(1f)) {
                        Text("${platform.label}官方无痕登录", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            statusTip,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariant,
                        )
                        if (!captured && remainSec > 0) {
                            Text("剩余 ${remainSec}s", fontSize = 10.sp, color = colors.onSurfaceVariant)
                        }
                    }
                    ActionIcon(onClick = onDismiss) {
                        Icon(AppIcons.Close, "关闭登录窗口")
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.softBg(LocalDark.current))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "支持双指缩放，扫码可先存图：",
                        fontSize = 11.sp,
                        color = palette.text(LocalDark.current),
                        modifier = Modifier.weight(1f),
                    )
                    when (platform) {
                        MusicPlatform.QQMUSIC -> {
                            if (hasQq) {
                                LinkButton(
                                    onClick = { withGalleryWrite { captureAndOpenApp(window, MusicOfficialApps.PKG_QQ, "QQ") } },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) { Text("存图开 QQ", fontSize = 11.sp) }
                            }
                            if (hasWechat) {
                                LinkButton(
                                    onClick = { withGalleryWrite { captureAndOpenApp(window, MusicOfficialApps.PKG_WECHAT, "微信") } },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) { Text("存图开微信", fontSize = 11.sp) }
                            }
                            if (!hasQq && !hasWechat) {
                                LinkButton(
                                    onClick = { withGalleryWrite { captureAndOpenApp(window, null, "相册") } },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) { Text("存当前页二维码", fontSize = 11.sp) }
                            }
                        }
                        MusicPlatform.KUGOU -> {
                            LinkButton(
                                onClick = { withGalleryWrite { captureAndOpenApp(window, if (hasKugou) MusicOfficialApps.PKG_KUGOU else null, "酷狗") } },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text(if (hasKugou) "存图开酷狗" else "存二维码", fontSize = 11.sp) }
                        }
                        MusicPlatform.NETEASE -> {
                            LinkButton(
                                onClick = { withGalleryWrite { captureAndOpenApp(window, if (hasNetease) MusicOfficialApps.PKG_NETEASE else null, "网易云") } },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text(if (hasNetease) "存图开网易云" else "存二维码", fontSize = 11.sp) }
                        }
                    }
                }

                if (!captured && remainSec > 0 && (pageLoadFailed || awaitingScan)) {
                    LinkButton(onClick = {
                        if (pageLoadFailed) {
                            pageLoadFailed = false
                            statusTip = "正在重新加载官方登录页…"
                            webViewRef?.loadUrl(MusicWebLoginConfig.startUrl(platform))
                        } else {
                            checking = true
                            statusTip = "正在检查登录状态…"
                            checks.trySend(Unit)
                        }
                    }) { Text(if (pageLoadFailed) "重新加载网页" else "检查登录状态", fontSize = 12.sp) }
                }

                // 无痕官方 WebView
                if (ready && !captured && remainSec > 0) AndroidView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webViewRef = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.userAgentString = MUSIC_WEB_USER_AGENT
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                            settings.setSupportMultipleWindows(false)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val uri = request?.url ?: return true
                                    val scheme = uri.scheme.orEmpty().lowercase()
                                    // QQ 音乐：仅在来自腾讯官方登录页时放行 wtloginmqq:// 并锁定官方 QQ 包名
                                    if (platform == MusicPlatform.QQMUSIC && scheme == "wtloginmqq" &&
                                        request.isForMainFrame && request.hasGesture() && MusicWebLoginConfig.isTencentLoginOrigin(view?.url)
                                    ) {
                                        runCatching {
                                            val qqIntent = Intent(Intent.ACTION_VIEW, uri)
                                                .setPackage(MusicOfficialApps.PKG_QQ)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            ctx.startActivity(qqIntent)
                                        }
                                        return true
                                    }
                                    if (scheme != "https" && scheme != "http") return true
                                    val host = uri.host.orEmpty()
                                    if (uri.userInfo != null || uri.port !in listOf(-1, if (scheme == "https") 443 else 80) ||
                                        !MusicWebLoginConfig.isAllowedNavigationHost(platform, host)) {
                                        statusTip = "已拦截非官方域名：$host"
                                        return true
                                    }
                                    if (scheme == "http") {
                                        val upgraded = uri.buildUpon().scheme("https").encodedAuthority(host).build().toString()
                                        view?.loadUrl(upgraded)
                                        return true
                                    }
                                    return false
                                }

                                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                    if (request.isForMainFrame && view === webViewRef && !captured) {
                                        pageLoadFailed = true
                                        statusTip = "官方登录页加载失败，请检查网络后重试"
                                    }
                                }

                                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                                    if (request.isForMainFrame && view === webViewRef && !captured) {
                                        pageLoadFailed = true
                                        statusTip = "官方登录页暂不可用（HTTP ${errorResponse.statusCode}）"
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (view !== webViewRef || remainSec <= 0 || captured || pageLoadFailed || awaitingScan) return
                                    statusTip = "请完成官方登录，时弦会自动验证账号"
                                }
                            }
                            loadUrl(MusicWebLoginConfig.startUrl(platform))
                        }
                    },
                )
            }
        }
    }
    if (qrChoices.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { qrChoices = emptyList() },
            title = { Text("选择页面二维码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("按网页中的位置选择，登录浮窗打开时请选择浮窗中的二维码。")
                    qrChoices.chunked(2).forEachIndexed { rowIndex, row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEachIndexed { columnIndex, code ->
                                val preview = remember(code) { MusicQrCodec.encodeQrBitmap(code, 168) }
                                OutlinedButton(onClick = {
                                    val launch = qrLaunch ?: return@OutlinedButton
                                    qrChoices = emptyList()
                                    savingQr = true
                                    scope.launch {
                                        try {
                                            saveQrAndOpenApp(code, launch.first, launch.second)
                                        } finally {
                                            savingQr = false
                                        }
                                    }
                                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(8.dp)) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        if (preview != null) Image(preview.asImageBitmap(), null, Modifier.size(58.dp))
                                        Text("第 ${rowIndex * 2 + columnIndex + 1} 个", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { LinkButton(onClick = { qrChoices = emptyList() }) { Text("取消") } },
        )
    }

}

private enum class NeteaseQrStage { Loading, Waiting, Scanned, Verifying, Connected, Retry }

/** 网易云原生二维码入口，显示扫码、授权和时弦账号验证各阶段。 */
@Composable
internal fun NeteaseQrLoginDialog(
    account: MusicAccountRecord?,
    onAuthorizedCookie: (String, (Boolean) -> Unit) -> Unit,
    onFallbackWebView: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val checks = rememberLoginChecks()
    val hasNetease = remember { MusicOfficialApps.isInstalled(context, MusicOfficialApps.PKG_NETEASE) }

    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var stage by remember { mutableStateOf(NeteaseQrStage.Loading) }
    var statusText by remember { mutableStateOf("") }
    var galleryTip by remember { mutableStateOf("") }
    var savingQr by remember { mutableStateOf(false) }
    var checkRequested by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    val withGalleryWrite = rememberGalleryWrite { galleryTip = "保存二维码到相册需要存储权限" }

    LaunchedEffect(reloadNonce) {
        stage = NeteaseQrStage.Loading
        qrBitmap = null
        galleryTip = ""
        checkRequested = false
        statusText = "正在向网易云申请登录二维码…"
        val session = try {
            OnlineMusicRepository.createNeteaseQrSession()
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (err: Exception) {
            stage = NeteaseQrStage.Retry
            statusText = (err as? MusicApiException)?.userMessage ?: "获取二维码失败，请检查网络后重试"
            return@LaunchedEffect
        }
        qrBitmap = withContext(Dispatchers.Default) { MusicQrCodec.encodeQrBitmap(session.qrUrl, 560) }
        if (qrBitmap == null) {
            stage = NeteaseQrStage.Retry
            statusText = "生成二维码失败，请点击刷新"
            return@LaunchedEffect
        }
        stage = NeteaseQrStage.Waiting
        statusText = "等待扫码，请使用网易云音乐 App 扫描二维码"
        var manuallyChecked = false
        val deadline = SystemClock.elapsedRealtime() + MusicWebLoginConfig.TIMEOUT_SECONDS * 1000L
        while (isActive) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) break
            withTimeoutOrNull(minOf(remaining, 2000L)) { checks.receive() }
            if (SystemClock.elapsedRealtime() >= deadline) break
            val polled = try {
                OnlineMusicRepository.pollNeteaseQrSession(session.unikey)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (err: Exception) {
                checkRequested = false
                val reason = (err as? MusicApiException)?.userMessage ?: "暂时无法连接网易云"
                statusText = "$reason，时弦会继续检查。"
                continue
            }
            manuallyChecked = manuallyChecked || checkRequested
            checkRequested = false
            when (polled) {
                NeteaseQrPollResult.Waiting -> statusText = when {
                    stage == NeteaseQrStage.Scanned -> "已扫码，请在网易云 App 中确认登录后返回时弦"
                    manuallyChecked -> "尚未收到扫码确认，请在网易云 App 中扫码并确认"
                    else -> "等待扫码，请使用网易云音乐 App 扫描二维码"
                }
                NeteaseQrPollResult.ScannedConfirming -> {
                    stage = NeteaseQrStage.Scanned
                    statusText = "已扫码，请在网易云 App 中确认登录后返回时弦"
                }
                NeteaseQrPollResult.Expired -> {
                    stage = NeteaseQrStage.Retry
                    statusText = "二维码已过期，请点击刷新"
                    return@LaunchedEffect
                }
                NeteaseQrPollResult.MissingSession -> {
                    stage = NeteaseQrStage.Retry
                    statusText = "网易云已确认扫码，但未返回可用的登录会话。请刷新二维码或改用网页登录。"
                    return@LaunchedEffect
                }
                is NeteaseQrPollResult.Authorized -> {
                    stage = NeteaseQrStage.Verifying
                    statusText = "已收到登录确认，正在验证网易云账号…"
                    onAuthorizedCookie(polled.normalizedCookie) { verified ->
                        stage = if (verified) NeteaseQrStage.Connected else NeteaseQrStage.Retry
                        statusText = if (verified) "网易云音乐登录成功，账号已连接"
                        else "暂未完成账号验证。请重试，或返回账号管理查看状态。"
                    }
                    return@LaunchedEffect
                }
            }
        }
        stage = NeteaseQrStage.Retry
        statusText = "扫码等待超时，请刷新后重试"
    }

    if (stage == NeteaseQrStage.Connected || stage == NeteaseQrStage.Verifying) {
        MusicLoginResultDialog(
            platform = MusicPlatform.NETEASE,
            account = account,
            verified = true.takeIf { stage == NeteaseQrStage.Connected },
            status = statusText,
            onRetry = { reloadNonce++ },
            onDismiss = onDismiss,
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MusicPlatformIcon(MusicPlatform.NETEASE, size = 22.dp)
                Text("网易云音乐扫码登录")
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (stage == NeteaseQrStage.Loading || stage == NeteaseQrStage.Verifying) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                }
                val bmp = qrBitmap
                if (stage == NeteaseQrStage.Waiting && bmp != null) {
                    Box(
                        modifier = Modifier.size(178.dp).clip(RoundedCornerShape(16.dp))
                            .background(Color.White).padding(6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = remember(bmp) { BitmapPainter(bmp.asImageBitmap()) },
                            contentDescription = "网易云登录二维码",
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Text(
                    statusText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (stage == NeteaseQrStage.Waiting && bmp != null) {
                    TonalButton(
                        onClick = {
                            withGalleryWrite {
                                if (stage != NeteaseQrStage.Waiting || qrBitmap !== bmp || savingQr) return@withGalleryWrite
                                savingQr = true
                                scope.launch {
                                    try {
                                        val res = withContext(Dispatchers.IO) {
                                            MusicOfficialApps.saveQrBitmapToGallery(context, bmp, "hourchord_netease_qr")
                                        }
                                        if (stage != NeteaseQrStage.Waiting || qrBitmap !== bmp) return@launch
                                        res.onSuccess {
                                            galleryTip = if (hasNetease && MusicOfficialApps.launchApp(context, MusicOfficialApps.PKG_NETEASE)) {
                                                "二维码已保存。请在网易云扫一扫中选相册图片。"
                                            } else {
                                                "二维码已保存。请打开网易云 App 扫一扫并选相册图片。"
                                            }
                                        }.onFailure {
                                            galleryTip = "保存二维码失败，请检查相册写入权限后重试"
                                        }
                                    } finally {
                                        savingQr = false
                                    }
                                }
                            }
                        },
                        enabled = !savingQr,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (hasNetease) "保存二维码并打开网易云" else "保存二维码到相册")
                    }
                    if (galleryTip.isNotEmpty()) Text(galleryTip, fontSize = 12.sp, textAlign = TextAlign.Center)
                }
                if (stage == NeteaseQrStage.Waiting || stage == NeteaseQrStage.Scanned) {
                    OutlineButton(
                        onClick = {
                            checkRequested = true
                            statusText = "正在查询网易云登录状态…"
                            checks.trySend(Unit)
                        },
                        enabled = !checkRequested,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("检查登录状态") }
                }
                if (stage == NeteaseQrStage.Retry) {
                    OutlineButton(onClick = { reloadNonce++ }, modifier = Modifier.fillMaxWidth()) { Text("刷新二维码") }
                }
            }
        },
        dismissButton = {
            if (stage != NeteaseQrStage.Verifying && stage != NeteaseQrStage.Connected) {
                LinkButton(onClick = onFallbackWebView) { Text("改用官方网页登录") }
            }
        },
        confirmButton = {
            LinkButton(onClick = onDismiss) { Text(if (stage == NeteaseQrStage.Connected) "完成" else "关闭") }
        },
    )
}

@Composable
private fun MusicLoginResultDialog(
    platform: MusicPlatform,
    account: MusicAccountRecord?,
    verified: Boolean?,
    status: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = MusicBrandPalette.forPlatform(platform)
    val accent = palette.text(LocalDark.current)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                Modifier.size(60.dp).clip(RoundedCornerShape(18.dp)).background(palette.softBg(LocalDark.current)),
                contentAlignment = Alignment.Center,
            ) {
                MusicPlatformIcon(platform, size = 32.dp)
            }
        },
        title = { Text(platform.label + "账号") },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (verified == true) Icon(AppIcons.CheckCircleOutline, null, tint = accent, modifier = Modifier.size(20.dp))
                    if (verified == null) CircularProgressIndicator(Modifier.size(20.dp), color = accent, strokeWidth = 2.dp)
                    Text(
                        when (verified) {
                            true -> "登录成功 · 已验证"
                            false -> "登录尚未完成"
                            null -> "正在验证"
                        },
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.titleSmall,
                        color = accent,
                    )
                }
                Text(
                    if (verified == true) {
                        val identity = listOfNotNull(
                            account?.nickname?.takeIf(String::isNotBlank),
                            account?.accountHint?.takeIf(String::isNotBlank),
                            account?.membership?.takeUnless { it == MusicMembership.UNKNOWN }?.label,
                            "会话已加密保存在本机",
                        ).joinToString(" · ")
                        identity
                    } else status,
                    textAlign = TextAlign.Center,
                )
            }
        },
        confirmButton = {
            when (verified) {
                true -> PrimaryButton(onClick = onDismiss) { Text("完成") }
                false -> PrimaryButton(onClick = onRetry) { Text("重新登录") }
                null -> LinkButton(onClick = onDismiss) { Text("关闭") }
            }
        },
        dismissButton = {
            if (verified == false) LinkButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}
