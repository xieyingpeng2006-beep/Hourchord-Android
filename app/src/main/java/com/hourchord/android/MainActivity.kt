package com.hourchord.android

import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.CalendarContract
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

class MainActivity : ComponentActivity() {
    private val appLock = AppLock(this)
    private var hideSystemButtons = true
    private val workbench: WorkbenchModel by viewModels()
    private val markdownExport = registerForActivityResult(ActivityResultContracts.CreateDocument(ArtifactExportFormat.MARKDOWN.mimeType)) {
        workbench.completeArtifactExport(ArtifactExportFormat.MARKDOWN, it)
    }
    private val textExport = registerForActivityResult(ActivityResultContracts.CreateDocument(ArtifactExportFormat.TEXT.mimeType)) {
        workbench.completeArtifactExport(ArtifactExportFormat.TEXT, it)
    }

    private fun exportArtifact(messageId: String, format: ArtifactExportFormat) {
        val fileName = workbench.beginArtifactExport(messageId, format) ?: return
        val launcher = when (format) {
            ArtifactExportFormat.MARKDOWN -> markdownExport
            ArtifactExportFormat.TEXT -> textExport
        }
        try {
            launcher.launch(fileName)
        } catch (_: ActivityNotFoundException) {
            workbench.artifactPickerUnavailable(format)
        } catch (_: SecurityException) {
            workbench.artifactPickerUnavailable(format)
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyNavigationMode()
        appLock.refresh()
        handleReminderLink(intent)
        setContent {
            val model = workbench
            val snapshot by model.data.collectAsStateWithLifecycle()
            val dark = when (snapshot?.option("theme")) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            val taps = WindowInsets.tappableElementIgnoringVisibility
            val navigation = WindowInsets.navigationBarsIgnoringVisibility
            val density = LocalDensity.current
            val direction = LocalLayoutDirection.current
            val hasNavigationInsets = navigation.getBottom(density) + navigation.getLeft(density, direction) + navigation.getRight(density, direction) > 0
            val hasSystemButtons = Build.VERSION.SDK_INT < 29 ||
                taps.getBottom(density) + taps.getLeft(density, direction) + taps.getRight(density, direction) > 0
            // 仅切换状态栏与导航栏图标明暗，避免每次切换浅色/深色重调 enableEdgeToEdge 与 hide/show 导致 insets 震荡跳屏
            LaunchedEffect(dark) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
                if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            }
            // 仅在系统导航模式真实变化时同步隐藏/显示系统栏，避免键盘每次收回触发 insets 震荡
            LaunchedEffect(hasNavigationInsets, hasSystemButtons) {
                if (hasNavigationInsets && hideSystemButtons != hasSystemButtons) {
                    hideSystemButtons = hasSystemButtons
                    applyNavigationMode()
                }
            }
            val appearance = remember(snapshot?.options) { snapshot?.appearance() ?: AppAppearance() }
            HourchordTheme(dark) {
                appLock.Gate {
                    CompositionLocalProvider(LocalAppearance provides appearance) {
                        MaterialWallpaperHost(WallpaperTarget.APP) { HourchordApp(model, snapshot, ::exportArtifact) }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        appLock.refresh()
        LocalSenseVoiceEngine.onUiVisibilityChanged(true)
    }

    override fun onStop() {
        appLock.background()
        LocalSenseVoiceEngine.onUiVisibilityChanged(false)
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        LocalSenseVoiceEngine.onTrimMemory(level)
    }

    override fun onResume() {
        super.onResume()
        workbench.refreshReminders()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleReminderLink(intent)
    }

    private fun handleReminderLink(intent: Intent) {
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        if (intent.action == Intent.ACTION_VIEW) {
            val begin = runCatching {
                intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, Long.MIN_VALUE)
            }.getOrDefault(Long.MIN_VALUE)
            val link = parseCalendarViewLink(intent.dataString, intent.type, begin)
            if (link != null) workbench.openCalendarViewLink(link)
            else workbench.notify("无法读取此日历链接。")
            return
        }
        if (intent.action == OPEN_MUSIC) {
            workbench.openMusicLink()
            return
        }
        if (intent.action != OPEN_REMINDER) return
        val id = intent.getStringExtra(REMINDER_RECEIPT) ?: return
        if (id.length <= 160 && (id.startsWith("reminder:") || id.startsWith("run:"))) workbench.openReminderLink(id)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyNavigationMode()
    }

    private fun applyNavigationMode() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (hideSystemButtons) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.navigationBars())
        } else {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.show(WindowInsetsCompat.Type.navigationBars())
        }
    }
}

val LocalDark = compositionLocalOf { false }
val FloatingNavSpace = compositionLocalOf { 0.dp }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HourchordTheme(dark: Boolean, content: @Composable () -> Unit) {
    val hc = if (dark) HcDarkColors else HcLightColors
    CompositionLocalProvider(
        LocalDark provides dark,
        LocalHcColors provides hc,
        LocalRippleConfiguration provides null,
    ) {
        MaterialTheme(
            colorScheme = if (dark) HcDarkColorScheme else HcLightColorScheme,
            typography = HcTypography,
            shapes = HcShapes,
            content = content,
        )
    }
}

internal data class KeyboardDockTransition(
    val contentBottomPadPx: Int,
    val dockAlpha: Float,
    val dockTranslationYPx: Float,
    val dockInteractive: Boolean,
)

/**
 * 连续逐帧计算键盘弹出/收回时的内容底部收缩量与底部悬浮导航淡隐状态：
 * - 一级页保留 dockSpacePx，键盘位于 [0..dockSpacePx] 期间内容区零收缩（输入条不塌陷），
 *   悬浮导航栏在 GPU 层同步平滑淡隐并轻微下沉；
 * - 键盘超过 dockSpacePx 后，内容区以 1:1 像素精度紧贴键盘上沿平滑抬升；
 * - 二级页无悬浮导航时，内容区直接 1:1 紧贴键盘上沿滑升与回落。
 */
internal fun computeKeyboardDockTransition(
    imeBottomPx: Int,
    dockSpacePx: Int,
    hasFloatingDock: Boolean,
    voiceOverlayActive: Boolean,
    maxTranslationPx: Float,
): KeyboardDockTransition {
    val safeIme = imeBottomPx.coerceAtLeast(0)
    val safeDock = if (hasFloatingDock) dockSpacePx.coerceAtLeast(0) else 0
    val contentBottomPadPx = (safeIme - safeDock).coerceAtLeast(0)
    if (!hasFloatingDock || voiceOverlayActive) {
        return KeyboardDockTransition(
            contentBottomPadPx = contentBottomPadPx,
            dockAlpha = 0f,
            dockTranslationYPx = if (voiceOverlayActive) maxTranslationPx * 0.4f else 0f,
            dockInteractive = false,
        )
    }
    val fadeDistance = (safeDock * 0.65f).coerceAtLeast(1f)
    val progress = (safeIme / fadeDistance).coerceIn(0f, 1f)
    return KeyboardDockTransition(
        contentBottomPadPx = contentBottomPadPx,
        dockAlpha = 1f - progress,
        dockTranslationYPx = progress * maxTranslationPx,
        dockInteractive = safeIme == 0,
    )
}

/**
 * 在 layout 阶段读取实时键盘高度并收缩底部空间，避免键盘 60/120fps 动画帧触发整树重组。
 * API 30+ 直接 1:1 锁帧跟随系统 WindowInsetsAnimation；API 28-29 自动做轻量化平滑补间。
 */
private fun Modifier.smoothImeBottomPadding(
    ime: WindowInsets,
    reserveBottomPx: Int,
    legacyImePxProvider: (() -> Int)? = null,
): Modifier = layout { measurable, constraints ->
    val imePx = legacyImePxProvider?.invoke() ?: ime.getBottom(this)
    val padBottom = smoothImePadBottomPx(imePx, reserveBottomPx)
    val childConstraints = constraints.offset(vertical = -padBottom)
    val placeable = measurable.measure(childConstraints)
    layout(constraints.maxWidth, smoothImeReportedHeightPx(placeable.height, padBottom)) {
        placeable.placeRelative(0, 0)
    }
}

/** 键盘平滑底部预留量：键盘高于底部预留时取差值，否则不额外收缩。 */
internal fun smoothImePadBottomPx(imeBottomPx: Int, reserveBottomPx: Int): Int =
    (imeBottomPx - reserveBottomPx).coerceAtLeast(0)

/**
 * 报告高度必须等于「子布局实测高度 + padBottom」，而不能直接取 constraints.maxHeight：
 * Scaffold 的 snackbarHost 槽以宽松约束测量，若报告整屏高度会把 Toast 容器撑满全屏、
 * 子内容顶到屏幕最上方（授权成功提示曾因此覆盖状态栏）。主内容路径子布局为 fillMaxSize，
 * 实测高度 = 屏高 - padBottom，报告高度仍等于屏高，视觉保持不变。
 */
internal fun smoothImeReportedHeightPx(measuredChildHeightPx: Int, padBottomPx: Int): Int =
    (measuredChildHeightPx + padBottomPx).coerceAtLeast(0)

@Composable
private fun HourchordApp(
    model: WorkbenchModel, snapshot: Snapshot?, exportArtifact: (String, ArtifactExportFormat) -> Unit,
) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val musicContext = LocalContext.current
    val playbackState = MusicPlayerController.state.collectAsStateWithLifecycle()
    val hasMusicTrack by remember(playbackState) { derivedStateOf { playbackState.value.trackId.isNotEmpty() } }
    var dockQueueOpen by rememberSaveable { mutableStateOf(false) }
    var dockFullPlayerOpen by rememberSaveable { mutableStateOf(false) }
    val selected = Tab.entries.firstOrNull { it.route == route }
    LaunchedEffect(hasMusicTrack, selected != null) {
        if (!hasMusicTrack || selected == null) dockFullPlayerOpen = false
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    androidx.lifecycle.compose.LifecycleResumeEffect(snapshot?.options) {
        if (snapshot != null) model.syncNotificationListenerState(snapshot)
        onPauseOrDispose {}
    }
    LaunchedEffect(snapshot != null, lifecycle) {
        val initial = snapshot ?: return@LaunchedEffect
        MusicPlayerController.restoreSessionIfIdle(
            parsePlaybackSession(initial.option(MUSIC_LAST_SESSION_OPTION)),
            initial[Kind.TRACK].associateBy { it.id },
            initial.onlineFavoriteKeys(),
        )
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                model.maintainMusicAccountsIfDue()
                delay(15 * 60 * 1000L)
            }
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val notice by model.notice.collectAsStateWithLifecycle()
    val noticeBanner by model.noticeBanner.collectAsStateWithLifecycle()
    val modelSwitch by model.modelSwitch.collectAsStateWithLifecycle()
    val calendarLink by model.calendarViewLink.collectAsStateWithLifecycle()
    var openedCalendarOccurrence by remember { mutableStateOf<SourcedCalendarOccurrence?>(null) }
    val reminderLink by model.reminderLink.collectAsStateWithLifecycle()
    val musicLink by model.musicLink.collectAsStateWithLifecycle()
    val voiceOverlayActive by model.voiceOverlayActive.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val bottomGestures = WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom)
    val safeBottom = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).union(bottomGestures)
    val systemBottom = safeBottom.asPaddingValues().calculateBottomPadding()
    val hasPrimaryDock = selected != null && snapshot != null
    val dockMetrics = computeFloatingDockMetrics(density.fontScale)
    // 全五个一级页统一展示一体化底部迷你播放器，保持导航栏高度恒定不跳动
    val showDockPlayer = selected != null && hasMusicTrack && LocalAppearance.current.keepMiniPlayer
    val dockHeight = dockMetrics.heightDp.dp + if (showDockPlayer) FloatingDockPlayerHeight else 0.dp
    val dockSpaceDp = dockHeight + FloatingDockBottomGap + systemBottom + 6.dp
    // 恒定供一级页预留底部空间，键盘弹出/收回期间不发生布尔跳变，彻底消除输入条塌陷与整树重组
    val floatingSpace = if (hasPrimaryDock) dockSpaceDp else 0.dp
    val floatingSpacePx = with(density) { floatingSpace.roundToPx() }
    val maxDockSlidePx = with(density) { 14.dp.toPx() }
    val primaryRoutes = remember { Tab.entries.mapTo(hashSetOf()) { it.route } }
    val animateMotion = ValueAnimator.areAnimatorsEnabled()
    // API 28-29 无原生逐帧 WindowInsetsAnimation，使用轻量补间平滑；API 30+ 直接零延迟 1:1 逐帧读取
    val legacyImePxState: State<Int>? = if (Build.VERSION.SDK_INT < 30) {
        val raw = imeInsets.getBottom(density)
        animateIntAsState(
            targetValue = raw,
            animationSpec = tween(if (animateMotion) 180 else 0, easing = FastOutSlowInEasing),
            label = "旧系统键盘平滑",
        )
    } else null
    val legacyImeProvider: (() -> Int)? = legacyImePxState?.let { state -> { state.value } }
    val voiceDockAlpha by animateFloatAsState(
        targetValue = if (voiceOverlayActive) 0f else 1f,
        animationSpec = tween(if (animateMotion) 130 else 0),
        label = "语音覆层导航淡隐",
    )
    var lastSelectedTab by remember { mutableStateOf(Tab.TODAY) }
    if (selected != null) lastSelectedTab = selected
    val snackBaseBottom = if (floatingSpace > 0.dp) floatingSpace else systemBottom
    LaunchedEffect(route) {
        if (route != Tab.ASSISTANT.route) model.setVoiceOverlayActive(false)
    }
    LaunchedEffect(noticeBanner) {
        val banner = noticeBanner ?: return@LaunchedEffect
        if (banner.actionLabel != null && banner.undoTokenId != null) {
            val remaining = banner.expiresAtMs - android.os.SystemClock.elapsedRealtime()
            val result = if (remaining > 0) kotlinx.coroutines.withTimeoutOrNull(remaining) {
                snackbar.showSnackbar(
                    message = banner.message,
                    actionLabel = banner.actionLabel,
                    duration = SnackbarDuration.Indefinite,
                )
            } else null
            if (result == SnackbarResult.ActionPerformed) {
                model.undoProposal(banner.undoTokenId)
                return@LaunchedEffect
            }
        } else {
            snackbar.showSnackbar(banner.message)
        }
        model.clearNoticeBanner(banner)
    }
    LaunchedEffect(musicLink, snapshot != null, route != null) {
        if (musicLink && snapshot != null && route != null) {
            model.consumeMusicLink()
            nav.navigate("music") { launchSingleTop = true }
        }
    }
    val notification = reminderLink?.let { snapshot?.find(it) }
    LaunchedEffect(reminderLink, notification, route != null) {
        val link = reminderLink ?: return@LaunchedEffect
        if (snapshot == null || route == null || notification == null) return@LaunchedEffect
        model.takeReminderLink(link)
        model.readReminder(notification.id)
        when (notification.kind) {
            Kind.AUTOMATION_RUN -> nav.openAutomationRun(notification.id)
            Kind.REMINDER -> snapshot.find(notification.parent)?.takeIf { it.kind.supportsReminders() }?.let { nav.edit(it.kind, it) }
            else -> Unit
        }
    }
    LaunchedEffect(calendarLink, route != null, snapshot != null) {
        val link = calendarLink ?: return@LaunchedEffect
        if (snapshot == null || route == null) return@LaunchedEffect
        val zone = java.time.ZoneId.systemDefault()
        val item = model.resolveCalendarViewLink(link, zone)
        model.consumeCalendarViewLink(link)
        val day = item?.event?.startDay(zone) ?: link.day(zone)
        if (day != null) nav.navigate("timeline?day=$day") { launchSingleTop = true }
        openedCalendarOccurrence = item
        if (item == null && link.eventId != null) {
            model.notify(if (day == null) "无法读取该系统日历条目，请检查日历权限。"
                else "已定位日期，暂时无法读取该系统日历条目。")
        }
    }
    openedCalendarOccurrence?.let { item ->
        SystemCalendarDetailDialog(
            item = item, zone = java.time.ZoneId.systemDefault(), model = model,
            snapshot = snapshot,
            onViewInApp = { openedCalendarOccurrence = null },
            onDismiss = { openedCalendarOccurrence = null },
        )
    }
    // Scaffold 恒定只消费左右安全区，顶部状态栏与底部手势区由各页面容器自行稳定承担，
    // 键盘高度在 layout/draw 阶段逐帧平滑消费，彻底消除切页跳屏与键盘开合卡顿。
    val snackBaseBottomPx = with(density) { snackBaseBottom.roundToPx() }
    Box(Modifier.fillMaxSize()) {
        WallpaperLayer(WallpaperTarget.APP, Modifier.matchParentSize(), play = selected != null && !dockFullPlayerOpen)
        Scaffold(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
            contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime).only(WindowInsetsSides.Horizontal),
            snackbarHost = {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .smoothImeBottomPadding(imeInsets, snackBaseBottomPx, legacyImeProvider)
                        .padding(start = 20.dp, end = 20.dp, bottom = snackBaseBottom + 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SnackbarHost(snackbar) { data ->
                        HcToastPill(data)
                    }
                }
            },
        ) { insets ->
            if (snapshot == null) {
                Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) {
                    if (notice == null) CircularProgressIndicator() else OutlineButton(onClick = { model.refresh() }) { Text("重试读取本机数据") }
                }
                return@Scaffold
            }
            val dockPlayerOverlayVisible = dockFullPlayerOpen && hasMusicTrack && selected != null
            val underlyingSemantics = if (dockPlayerOverlayVisible) Modifier.clearAndSetSemantics {} else Modifier
            Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets), contentAlignment = Alignment.TopCenter) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(underlyingSemantics)
                        .smoothImeBottomPadding(
                            ime = imeInsets,
                            reserveBottomPx = if (hasPrimaryDock) floatingSpacePx else 0,
                            legacyImePxProvider = legacyImeProvider,
                        ),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    CompositionLocalProvider(
                        FloatingNavSpace provides floatingSpace,
                        LocalUserAvatarPath provides snapshot.option(USER_AVATAR_OPTION),
                    ) {
                        NavHost(
                            navController = nav,
                            startDestination = Tab.TODAY.route,
                            modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
                            enterTransition = {
                                if (!ValueAnimator.areAnimatorsEnabled()) EnterTransition.None
                                else if (targetState.destination.route in primaryRoutes) fadeIn(tween(90, easing = FastOutSlowInEasing))
                                else slideInHorizontally(tween(185, easing = FastOutSlowInEasing)) { it / 5 } + fadeIn(tween(145))
                            },
                            exitTransition = {
                                if (!ValueAnimator.areAnimatorsEnabled()) ExitTransition.None
                                else if (targetState.destination.route in primaryRoutes) fadeOut(tween(75, easing = FastOutSlowInEasing))
                                else fadeOut(tween(120))
                            },
                            popEnterTransition = {
                                if (!ValueAnimator.areAnimatorsEnabled()) EnterTransition.None
                                else fadeIn(tween(120, easing = FastOutSlowInEasing))
                            },
                            popExitTransition = {
                                if (!ValueAnimator.areAnimatorsEnabled()) ExitTransition.None
                                else if (initialState.destination.route in primaryRoutes) fadeOut(tween(75, easing = FastOutSlowInEasing))
                                else slideOutHorizontally(tween(175, easing = FastOutSlowInEasing)) { it / 4 } + fadeOut(tween(130))
                            },
                        ) {
                            composable("today") { TodayScreen(snapshot, model, nav) }
                            composable("workspace") { WorkspaceScreen(snapshot, nav) }
                            composable("assistant") { ChatScreen(snapshot, model, nav, exportArtifact) }
                            composable("chat-search") { ChatSearchScreen(snapshot, model, nav) }
                            composable(SYSTEM_CALENDAR_ROUTE) { SystemCalendarScreen(snapshot, model, nav) }
                            composable(
                                "timeline?day={day}",
                                arguments = listOf(navArgument("day") {
                                    type = NavType.StringType
                                    defaultValue = ""
                                }),
                                enterTransition = { timelineEnterTransition() },
                                exitTransition = { timelineExitTransition() },
                                popEnterTransition = { timelineEnterTransition() },
                                popExitTransition = { timelineExitTransition() },
                            ) { back ->
                                Timeline24hScreen(
                                    snapshot = snapshot,
                                    model = model,
                                    nav = nav,
                                    initialDay = back.arguments?.getString("day").orEmpty(),
                                )
                            }
                            composable("tasks") { TasksScreen(snapshot, nav) }
                            composable("automations") { AutomationsScreen(snapshot, nav) }
                            composable("automation-history") { AutomationHistoryScreen(snapshot, nav) }
                            composable("automation/{id}?template={template}", arguments = listOf(navArgument("template") {
                                type = NavType.StringType
                                defaultValue = ""
                            })) { back ->
                                val id = back.arguments?.getString("id")
                                val item = id?.let(snapshot::find)?.takeIf { it.kind == Kind.AUTOMATION }
                                val preset = AutomationTemplate.entries.firstOrNull { it.name == back.arguments?.getString("template") }
                                if (id == "new" || item != null) AutomationEditor(item, preset, snapshot, model, nav)
                                else Page("定时任务详情", back = { nav.popBackStack() }) { Muted("这条定时任务已不可用。") }
                            }
                            composable("automation-run/{id}") { back ->
                                val run = back.arguments?.getString("id")?.let(snapshot::find)?.takeIf { it.kind == Kind.AUTOMATION_RUN }
                                AutomationRunScreen(run, snapshot, nav)
                            }
                            composable("me") { MeScreen(snapshot, model, nav) }
                            composable("brief") { BriefScreen(snapshot, model, nav) }
                            composable("brief-history") { BriefHistoryScreen(snapshot, nav) }
                            composable("brief-report/{id}") { back ->
                                val report = back.arguments?.getString("id")?.let(snapshot::find)?.takeIf { it.kind == Kind.BRIEF }
                                BriefReportScreen(report, snapshot, model, nav)
                            }
                            composable("brief-settings") { BriefSettingsScreen(snapshot, model, nav) }
                            composable("activity") { ActivityScreen(snapshot, model, nav) }
                            composable("whale") { WhaleScreen(snapshot, model, nav) }
                            composable("sessions") { SessionsScreen(snapshot, model, nav) }
                            composable("memory") { MemoryScreen(snapshot, nav) }
                            composable("model") { ModelsScreen(snapshot, model, nav) }
                            composable("model-config/custom") {
                                ModelProfileScreen(snapshot, profile = null, presetChannel = null, isNew = true, active = false, model = model, nav = nav)
                            }
                            composable("model-config/channel/{channel}") { back ->
                                val provider = back.arguments?.getString("channel")?.let { key ->
                                    ModelChannel.entries.firstOrNull { it.name == key }
                                }
                                ModelProfileScreen(snapshot, profile = null, presetChannel = provider, isNew = true, active = false, model = model, nav = nav)
                            }
                            composable("model-config/{id}") { back ->
                                val id = back.arguments?.getString("id")
                                val profile = snapshot.modelProfiles().firstOrNull { it.id == id }
                                ModelProfileScreen(snapshot, profile, presetChannel = null, isNew = id == "new", active = snapshot.activeModelProfile()?.id == id, model = model, nav = nav)
                            }
                            composable("usage") { UsageCenterScreen(snapshot, model, nav) }
                            composable(WEB_SEARCH_SETTINGS_ROUTE) { WebSearchSettingsScreen(snapshot, model, nav) }
                            composable("privacy") { PrivacyScreen(snapshot, model, nav) }
                            composable("backup-restore") { BackupRestoreScreen(model, nav) }
                            composable("settings") { SettingsScreen(snapshot, model, nav) }
                            composable(AGENT_PERMISSIONS_ROUTE) { AgentPermissionsScreen(snapshot, model, nav) }
                            composable(AGENT_CAPABILITIES_ROUTE) { AgentCapabilitiesScreen(snapshot, model, nav) }
                            composable(APP_PERMISSIONS_ROUTE) { AppPermissionsScreen(snapshot, model, nav) }
                            composable(AUDIO_JOURNAL_ROUTE) { AudioJournalScreen(snapshot, model, nav) }
                            composable(
                                DEVICE_DATA_ROUTE_PATTERN,
                                arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "contacts" }),
                            ) { back ->
                                DeviceDataScreen(
                                    initialTabKey = back.arguments?.getString("tab").orEmpty(),
                                    snapshot = snapshot,
                                    model = model,
                                    nav = nav,
                                )
                            }
                            composable(APPEARANCE_ROUTE) { WallpaperSettingsScreen(snapshot, model, nav) }
                            composable("reminder-settings") { ReminderSettingsScreen(snapshot, model, nav) }
                            composable("devices") { DevicesScreen(snapshot, model, nav) }
                            composable("$SYNC_PAIR_ROUTE?address={address}", arguments = listOf(navArgument("address") {
                                type = NavType.StringType
                                defaultValue = ""
                            })) { back ->
                                SyncPairScreen(back.arguments?.getString("address").orEmpty(), model, nav)
                            }
                            composable(SYNC_CONFLICTS_ROUTE) { SyncConflictsScreen(snapshot, model, nav) }
                            composable("music?panel={panel}", arguments = listOf(navArgument("panel") {
                                type = NavType.StringType
                                defaultValue = ""
                            })) { entry ->
                                MaterialWallpaperHost(WallpaperTarget.MUSIC) {
                                    MusicScreen(snapshot, model, nav, entry.arguments?.getString("panel").orEmpty())
                                }
                            }
                            composable("finance") { FinanceScreen(snapshot, model, nav) }
                            composable("finance-accounts") { FinanceAccountsScreen(snapshot, model, nav) }
                            composable("finance-import") { FinanceImportScreen(snapshot, model, nav) }
                            composable(
                                "list/{kind}?day={day}",
                                arguments = listOf(navArgument("day") { type = NavType.StringType; defaultValue = "" }),
                            ) { back ->
                                back.arguments?.getString("kind")?.let(Kind::valueOf)?.let { kind ->
                                    val initialDay = back.arguments?.getString("day").orEmpty()
                                    if (kind == Kind.FINANCE) FinanceScreen(snapshot, model, nav)
                                    else RecordsScreen(kind, snapshot, model, nav, initialDay = initialDay)
                                }
                            }
                            composable(
                                "entry/{kind}/{id}?day={day}&start={start}&end={end}",
                                arguments = listOf(
                                    navArgument("day") { type = NavType.StringType; defaultValue = "" },
                                    navArgument("start") { type = NavType.StringType; defaultValue = "" },
                                    navArgument("end") { type = NavType.StringType; defaultValue = "" },
                                ),
                            ) { back ->
                                val kind = back.arguments?.getString("kind")?.let(Kind::valueOf) ?: return@composable
                                val existing = snapshot.find(back.arguments?.getString("id").orEmpty())
                                EntryScreen(
                                    kind = kind,
                                    existing = existing,
                                    snapshot = snapshot,
                                    model = model,
                                    nav = nav,
                                    initialDay = back.arguments?.getString("day").orEmpty(),
                                    initialStart = back.arguments?.getString("start").orEmpty(),
                                    initialEnd = back.arguments?.getString("end").orEmpty(),
                                )
                            }
                        }
                    }
                }
                // 底部悬浮导航独立固定于屏底：切二级页/语音覆层时轻量淡隐，键盘弹出/收回期间不卸载组合树，
                // 完全在 GPU graphicsLayer 阶段随 WindowInsets.ime 像素高度 1:1 丝滑淡隐与回归。
                AnimatedVisibility(
                    visible = hasPrimaryDock && !voiceOverlayActive,
                    modifier = Modifier.align(Alignment.BottomCenter).then(underlyingSemantics),
                    enter = fadeIn(tween(if (animateMotion) 140 else 0)),
                    exit = fadeOut(tween(if (animateMotion) 100 else 0)),
                ) {
                    val appSelection = LocalAppearance.current[WallpaperTarget.APP]
                    val dockFadeColor = wallpaperEdgeColor(appSelection, LocalDark.current, top = false)
                    val isFlatBg = appSelection.preset.isFlat && appSelection.active == null
                    val dockFadeAlpha = if (isFlatBg) 1f else 0.72f
                    val dockBackdropHeight = dockHeight + FloatingDockBottomGap + systemBottom
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                val imePx = legacyImeProvider?.invoke() ?: imeInsets.getBottom(this)
                                val transition = computeKeyboardDockTransition(
                                    imeBottomPx = imePx,
                                    dockSpacePx = floatingSpacePx,
                                    hasFloatingDock = true,
                                    voiceOverlayActive = false,
                                    maxTranslationPx = maxDockSlidePx,
                                )
                                alpha = transition.dockAlpha * voiceDockAlpha
                                translationY = transition.dockTranslationYPx
                            },
                    ) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(dockBackdropHeight)
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to Color.Transparent,
                                        0.24f to dockFadeColor.copy(alpha = 0.34f * dockFadeAlpha),
                                        0.56f to dockFadeColor.copy(alpha = 0.78f * dockFadeAlpha),
                                        0.82f to dockFadeColor.copy(alpha = 0.96f * dockFadeAlpha),
                                        1.0f to dockFadeColor.copy(alpha = dockFadeAlpha),
                                    ),
                                ),
                        )
                        val player: (@Composable () -> Unit)? = if (showDockPlayer) {
                            {
                                FloatingDockPlayer(
                                    playbackState = playbackState,
                                    onOpen = { dockFullPlayerOpen = true },
                                    onTogglePlay = { MusicPlayerController.togglePlayPause(musicContext) },
                                    onOpenQueue = { dockQueueOpen = true },
                                )
                            }
                        } else null
                        FloatingDock(lastSelectedTab, safeBottom, dockMetrics, Modifier.align(Alignment.BottomCenter), player) { tab ->
                            val imePx = legacyImeProvider?.invoke() ?: imeInsets.getBottom(density)
                            if (imePx == 0 && !voiceOverlayActive && nav.currentDestination?.route != tab.route) {
                                nav.openTab(tab.route)
                            }
                        }
                    }
                }
                // 顶层轻量全屏播放器覆层（参考网易云：底部滑入/下拉滑出，不卸载一级页，返回直接回原主页面）
                AnimatedVisibility(
                    visible = dockPlayerOverlayVisible,
                    modifier = Modifier.fillMaxSize(),
                    enter = if (animateMotion) {
                        slideInVertically(tween(250, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(150))
                    } else EnterTransition.None,
                    exit = if (animateMotion) {
                        slideOutVertically(tween(210, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(140))
                    } else ExitTransition.None,
                ) {
                    DockCompactPlayerOverlay(
                        playbackState = playbackState,
                        snapshot = snapshot,
                        model = model,
                        onClose = { dockFullPlayerOpen = false },
                        onOpenQueue = { dockQueueOpen = true },
                        onOpenMusicLibrary = {
                            dockFullPlayerOpen = false
                            nav.navigate("music") { launchSingleTop = true }
                        },
                    )
                }
                if (selected != null) {
                    MusicQueuePanel(
                        playbackState = playbackState,
                        model = model,
                        open = dockQueueOpen,
                        onCleared = { dockFullPlayerOpen = false },
                        onDismiss = { dockQueueOpen = false },
                    )
                }
                modelSwitch?.let {
                    ModelSwitchDialog(it, onDismiss = model::dismissModelSwitch, onConfirm = model::confirmModelSwitch)
                }
            }
        }
    }
}

fun NavController.openTab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

fun NavController.showAssistantHome() {
    if (currentDestination?.route == "assistant" || popBackStack("assistant", inclusive = false)) return
    openTab("assistant")
    if (currentDestination?.route != "assistant") popBackStack("assistant", inclusive = false)
}

fun NavController.edit(
    kind: Kind,
    item: Entry? = null,
    day: String = "",
    start: String = "",
    end: String = "",
) {
    val params = buildList {
        if (day.isNotEmpty()) add("day=$day")
        if (start.isNotEmpty()) add("start=$start")
        if (end.isNotEmpty()) add("end=$end")
    }
    val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
    navigate("entry/${kind.name}/${item?.let { android.net.Uri.encode(it.id) } ?: "new"}$query")
}

fun NavController.openTimeline(day: String = "") {
    val query = if (day.isNotEmpty()) "?day=$day" else ""
    navigate("timeline$query") { launchSingleTop = true }
}

@Composable
private fun HcToastPill(data: SnackbarData) {
    val hc = hcColors
    val dark = LocalDark.current
    Surface(
        shape = CircleShape,
        color = hc.toastBg,
        shadowElevation = if (dark) 0.dp else 8.dp,
        border = BorderStroke(0.5.dp, Color.White.copy(alpha = if (dark) 0.16f else 0.12f)),
        modifier = Modifier.widthIn(max = 360.dp),
    ) {
        Row(
            modifier = Modifier.padding(
                start = 18.dp,
                end = if (data.visuals.actionLabel != null) 8.dp else 18.dp,
                top = 10.dp,
                bottom = 10.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = data.visuals.message,
                color = hc.toastFg,
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            data.visuals.actionLabel?.let { label ->
                TextButton(
                    onClick = { data.performAction() },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.heightIn(min = 32.dp),
                ) {
                    Text(label, color = hc.warm, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
internal fun CollapsedTopHeader(
    title: String,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    val animated = ValueAnimator.areAnimatorsEnabled()
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(if (animated) 180 else 0),
        label = "折叠顶栏渐显",
    )
    if (alpha <= 0.01f) return
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { this.alpha = alpha }
            .systemMaterial(colors.surface, if (dark) 0.96f else 0.97f, 0.dp, showHairline = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(48.dp)
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = hcColors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HcInsetDivider()
    }
}

@Composable
fun Page(
    title: String,
    subtitle: String? = null,
    back: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    body: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val collapseThresholdPx = with(LocalDensity.current) { 44.dp.toPx() }
    val showTopFade by remember(scroll) { derivedStateOf { scroll.value > 0 } }
    val showCollapsedTitle by remember(scroll, collapseThresholdPx) {
        derivedStateOf { back == null && scroll.value > collapseThresholdPx }
    }
    val showBottomFade by remember(scroll) { derivedStateOf { scroll.canScrollForward } }
    val statusTopDp = if (back == null) WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 0.dp
    val hasFloatingDock = FloatingNavSpace.current > 0.dp
    val bottomSafeDp = if (hasFloatingDock) {
        FloatingNavSpace.current
    } else {
        // 键盘高度已由外层 smoothImeBottomPadding 逐帧消费，这里只读稳定的系统手势安全区避免键盘动画期重组
        WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
            .union(WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom))
            .asPaddingValues()
            .calculateBottomPadding()
    }
    val edgeTop = todayGradientTopColor()
    val edgeBottom = todayGradientBottomColor()
    Box(Modifier.fillMaxSize()) {
        // 二级页垫独立壁纸底，避免页面过渡或预测性返回期间下层控件透底产生残影
        if (back != null) WallpaperLayer(WallpaperTarget.APP, Modifier.matchParentSize())
        Column(Modifier.fillMaxSize()) {
            if (back != null) DetailBar(title, back, trailing, scrolled = showTopFade)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(scroll)
                        .padding(
                            start = PageGutter,
                            end = PageGutter,
                            top = statusTopDp + PageSpacing,
                            bottom = PageSpacing,
                        ),
                    verticalArrangement = Arrangement.spacedBy(PageSpacing),
                ) {
                    if (back == null) PageTitle(title, subtitle, trailing) else if (subtitle != null) Muted(subtitle)
                    body()
                    Spacer(Modifier.height(5.dp + bottomSafeDp))
                }
                ScrollEdgeFades(
                    showTop = showTopFade && !showCollapsedTitle,
                    showBottom = showBottomFade && !hasFloatingDock,
                    topColor = edgeTop,
                    bottomColor = edgeBottom,
                    topHeight = if (back == null) statusTopDp + 18.dp else 18.dp,
                    bottomHeight = 20.dp + if (!hasFloatingDock) bottomSafeDp else 0.dp,
                )
                if (back == null) {
                    CollapsedTopHeader(
                        title = title,
                        visible = showCollapsedTitle,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }
    }
}

@Composable
fun ListPage(
    title: String,
    subtitle: String? = null,
    back: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val collapseThresholdPx = with(LocalDensity.current) { 44.dp.toPx() }
    val showTopFade by remember(state) { derivedStateOf { state.canScrollBackward } }
    val showCollapsedTitle by remember(state, collapseThresholdPx) {
        derivedStateOf {
            back == null && (state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > collapseThresholdPx)
        }
    }
    val showBottomFade by remember(state) { derivedStateOf { state.canScrollForward } }
    val statusTopDp = if (back == null) WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 0.dp
    val hasFloatingDock = FloatingNavSpace.current > 0.dp
    val bottomSafeDp = if (hasFloatingDock) {
        FloatingNavSpace.current
    } else {
        // 键盘高度已由外层 smoothImeBottomPadding 逐帧消费，这里只读稳定的系统手势安全区避免键盘动画期重组
        WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
            .union(WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom))
            .asPaddingValues()
            .calculateBottomPadding()
    }
    val edgeTop = todayGradientTopColor()
    val edgeBottom = todayGradientBottomColor()
    Box(Modifier.fillMaxSize()) {
        // 二级页垫独立壁纸底，避免页面过渡或预测性返回期间下层控件透底产生残影
        if (back != null) WallpaperLayer(WallpaperTarget.APP, Modifier.matchParentSize())
        Column(Modifier.fillMaxSize()) {
            if (back != null) DetailBar(title, back, trailing, scrolled = showTopFade)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = state,
                    contentPadding = PaddingValues(
                        start = PageGutter,
                        top = statusTopDp + PageSpacing,
                        end = PageGutter,
                        bottom = PageSpacing + 5.dp + bottomSafeDp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(PageSpacing),
                ) {
                    if (back == null) item { PageTitle(title, subtitle, trailing) } else if (subtitle != null) item { Muted(subtitle) }
                    content()
                }
                ScrollEdgeFades(
                    showTop = showTopFade && !showCollapsedTitle,
                    showBottom = showBottomFade && !hasFloatingDock,
                    topColor = edgeTop,
                    bottomColor = edgeBottom,
                    topHeight = if (back == null) statusTopDp + 18.dp else 18.dp,
                    bottomHeight = 20.dp + if (!hasFloatingDock) bottomSafeDp else 0.dp,
                )
                if (back == null) {
                    CollapsedTopHeader(
                        title = title,
                        visible = showCollapsedTitle,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }
    }
}

@Composable
internal fun DetailBar(
    title: String,
    back: () -> Unit,
    trailing: @Composable RowScope.() -> Unit = {},
    scrolled: Boolean = false,
) {
    val animated = ValueAnimator.areAnimatorsEnabled()
    val bgAlpha by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        animationSpec = tween(if (animated) 160 else 0),
        label = "详情顶栏滚动底",
    )
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val hc = hcColors
    Box(Modifier.fillMaxWidth()) {
        if (bgAlpha > 0.01f) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = bgAlpha }
                    .systemMaterial(colors.surface, if (dark) 0.96f else 0.97f, 0.dp, showHairline = false),
            )
        }
        Layout(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .heightIn(min = 52.dp)
                .padding(horizontal = 8.dp),
            content = {
                ActionIcon(onClick = back) {
                    Icon(AppIcons.ChevronLeft, "返回", Modifier.size(24.dp), tint = hc.accent)
                }
                Text(
                    text = title,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                    color = hc.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    content = trailing,
                )
            },
        ) { measurables, constraints ->
            val gap = 6.dp.roundToPx()
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val leadingPlaceable = measurables[0].measure(loose)
            val maxTrailing = (constraints.maxWidth - leadingPlaceable.width - gap).coerceAtLeast(0)
            val trailingPlaceable = measurables[2].measure(loose.copy(maxWidth = maxTrailing))
            val availTitleWidth = (constraints.maxWidth - leadingPlaceable.width - trailingPlaceable.width - gap * 2)
                .coerceAtLeast(0)
            val titlePlaceable = measurables[1].measure(loose.copy(maxWidth = availTitleWidth))
            val height = maxOf(
                constraints.minHeight,
                leadingPlaceable.height,
                titlePlaceable.height,
                trailingPlaceable.height,
            )
            val idealCenterX = (constraints.maxWidth - titlePlaceable.width) / 2
            val minTitleX = leadingPlaceable.width + gap
            val maxTitleX = (constraints.maxWidth - trailingPlaceable.width - gap - titlePlaceable.width)
                .coerceAtLeast(minTitleX)
            val titleX = if (idealCenterX in minTitleX..maxTitleX) idealCenterX else minTitleX
            layout(constraints.maxWidth, height) {
                leadingPlaceable.placeRelative(0, (height - leadingPlaceable.height) / 2)
                titlePlaceable.placeRelative(titleX, (height - titlePlaceable.height) / 2)
                trailingPlaceable.placeRelative(
                    constraints.maxWidth - trailingPlaceable.width,
                    (height - trailingPlaceable.height) / 2,
                )
            }
        }
        if (bgAlpha > 0.01f) {
            HcInsetDivider(
                Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer { alpha = bgAlpha },
            )
        }
    }
}

@Composable
fun PageTitle(title: String, subtitle: String? = null, action: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.headlineLarge, color = hcColors.label)
            if (subtitle != null) Muted(subtitle)
        }
        action()
    }
}

private val LocalInsidePanel = compositionLocalOf { false }

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .systemMaterial(colors.surface, if (dark) 0.78f else 0.84f, 20.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CompositionLocalProvider(LocalInsidePanel provides true) {
            content()
        }
    }
}

@Composable
internal fun GroupedPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .systemMaterial(colors.surface, if (dark) 0.78f else 0.84f, 20.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        content = content,
    )
}

@Composable
fun SectionTitle(title: String, action: String? = null, onClick: () -> Unit = {}) {
    val inPanel = LocalInsidePanel.current
    Row(
        modifier = if (inPanel) {
            Modifier.fillMaxWidth().padding(top = 0.dp, bottom = 2.dp)
        } else {
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = hcColors.secondaryLabel,
            modifier = Modifier.weight(1f),
        )
        if (action != null) {
            LinkButton(
                onClick = onClick,
                contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 2.dp, bottom = 2.dp),
                modifier = Modifier.heightIn(min = 32.dp),
            ) {
                Text(action, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, small: Boolean = false) {
    Text(
        text,
        modifier,
        color = hcColors.secondaryLabel,
        fontSize = if (small) 12.sp else 14.sp,
        lineHeight = if (small) 18.sp else 21.sp,
    )
}

@Composable
fun MenuRow(icon: ImageVector, title: String, detail: String? = null, action: () -> Unit) {
    MenuRow(
        title = title,
        detail = detail,
        leading = {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = hcColors.secondaryLabel,
            )
        },
        action = action,
    )
}

@Composable
internal fun MenuRow(title: String, detail: String?, leading: @Composable () -> Unit, action: () -> Unit) {
    val hc = hcColors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .actionFeedback(action = action)
            .heightIn(min = 52.dp)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.Medium,
                color = hc.label,
            )
            if (detail != null) Muted(detail, small = true)
        }
        Icon(AppIcons.KeyboardArrowRight, null, Modifier.size(16.dp), hc.tertiaryLabel)
    }
}

@Composable
fun Glyph(icon: ImageVector, tone: Color = hcColors.fill, size: Int = 39) {
    Box(
        Modifier.size(size.dp).clip(ContinuousRoundedShape((size * 0.30f).dp)).background(tone),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size((size * 0.50f).dp), tint = hcColors.secondaryLabel)
    }
}

@Composable
fun Empty(icon: ImageVector, title: String, detail: String = "", action: String? = null, onClick: () -> Unit = {}) {
    val hc = hcColors
    Panel {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, null, Modifier.size(38.dp), tint = hc.tertiaryLabel)
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = hc.label, textAlign = TextAlign.Center)
            if (detail.isNotBlank()) {
                Text(detail, fontSize = 14.sp, lineHeight = 20.sp, color = hc.secondaryLabel, textAlign = TextAlign.Center)
            }
            if (action != null) {
                LinkButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(action) }
            }
        }
    }
}

@Composable
internal fun todayGradientTopColor(): Color =
    wallpaperEdgeColor(LocalAppearance.current[WallpaperTarget.APP], LocalDark.current, top = true)

@Composable
private fun DockCompactPlayerOverlay(
    playbackState: State<PlaybackStateSnapshot>,
    snapshot: Snapshot,
    model: WorkbenchModel,
    onClose: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenMusicLibrary: () -> Unit,
) {
    val context = LocalContext.current
    val playback by playbackState
    if (playback.trackId.isEmpty()) return
    val rhythmMode = remember(snapshot.options) { snapshot.musicRhythmMode() }
    val rawLyrics = if (playback.source == MusicTrackSource.LOCAL) snapshot.option("lyrics.${playback.trackId}") else ""
    val lyricOffsetMs = snapshot.trackLyricOffsetMs(playback.trackId)
    MaterialWallpaperHost(WallpaperTarget.FULL_PLAYER) {
        ImmersiveMusicPlayerOverlay(
            playback = playback,
            activeTrack = null,
            rawLyrics = rawLyrics,
            lyricOffsetMs = lyricOffsetMs,
            rhythmMode = rhythmMode,
            onChangeRhythmMode = { model.saveMusicRhythmMode(it) },
            onClose = onClose,
            onToggleFavorite = { model.toggleCurrentPlaybackFavorite() },
            onCycleRepeat = {
                val next = MusicPlayerController.cycleRepeatMode(context)
                model.notify("播放模式：${next.label}")
            },
            onOpenQueue = onOpenQueue,
            onAddToPlaylist = {},
            onEditMetadata = {},
            onImportLrc = {},
            onEditLyrics = {},
            onSearchLyrics = {},
            refreshingLocalInfo = false,
            onChangeLyricOffset = { nextMs -> model.saveLyricOffset(playback.trackId, nextMs) },
            onRelink = {},
            onRemoveBroken = {},
            onOpenAccounts = { onOpenMusicLibrary() },
            compactMode = true,
            onOpenMusicLibrary = onOpenMusicLibrary,
        )
    }
}

@Composable
internal fun todayGradientBottomColor(): Color =
    wallpaperEdgeColor(LocalAppearance.current[WallpaperTarget.APP], LocalDark.current, top = false)
