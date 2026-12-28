package com.hourchord.android

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.core.graphics.scale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val PageGutter = 20.dp
val PageSpacing = 16.dp

@Composable
fun Modifier.pressMotion(
    source: MutableInteractionSource,
    pressedScale: Float = .97f,
    pressedAlpha: Float = .74f,
): Modifier {
    if (!ValueAnimator.areAnimatorsEnabled()) return this
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = HcMotion.pressSpring(),
        label = "按键缩放",
    )
    val pressAlpha by animateFloatAsState(
        targetValue = if (pressed) pressedAlpha else 1f,
        animationSpec = HcMotion.pressSpring(),
        label = "按键透明",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
        alpha = pressAlpha
    }
}

@Composable
fun Modifier.actionFeedback(
    role: Role = Role.Button,
    label: String? = null,
    longLabel: String? = null,
    longClick: (() -> Unit)? = null,
    action: () -> Unit,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val overlay = hcColors.pressOverlay
    val feedback = if (longClick == null) {
        clickable(interactionSource = interaction, indication = null, role = role, onClickLabel = label, onClick = action)
    } else {
        combinedClickable(
            interactionSource = interaction,
            indication = null,
            role = role,
            onClickLabel = label,
            onLongClickLabel = longLabel,
            onLongClick = longClick,
            onClick = action,
        )
    }
    return feedback
        .drawWithContent {
            drawContent()
            if (pressed) drawRect(overlay)
        }
        .pressMotion(interaction, pressedScale = .98f, pressedAlpha = .82f)
}

@Composable
private fun FeedbackControl(modifier: Modifier, content: @Composable (Modifier, MutableInteractionSource) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    content(modifier.pressMotion(interaction), interaction)
}

@Composable
fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val hc = hcColors
    FeedbackControl(modifier) { feedback, source ->
        Button(
            onClick = onClick,
            modifier = feedback,
            enabled = enabled,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = hc.accentFill,
                contentColor = hc.onAccentFill,
                disabledContainerColor = hc.fill,
                disabledContentColor = hc.tertiaryLabel,
            ),
            elevation = null,
            contentPadding = contentPadding,
            interactionSource = source,
            content = content,
        )
    }
}

@Composable
fun TonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val hc = hcColors
    FeedbackControl(modifier) { feedback, source ->
        FilledTonalButton(
            onClick = onClick,
            modifier = feedback,
            enabled = enabled,
            shape = CircleShape,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = hc.fill,
                contentColor = hc.accent,
                disabledContainerColor = hc.fillSecondary,
                disabledContentColor = hc.tertiaryLabel,
            ),
            elevation = null,
            contentPadding = contentPadding,
            interactionSource = source,
            content = content,
        )
    }
}

@Composable
fun OutlineButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val hc = hcColors
    val dark = LocalDark.current
    FeedbackControl(modifier) { feedback, source ->
        OutlinedButton(
            onClick = onClick,
            modifier = feedback,
            enabled = enabled,
            shape = CircleShape,
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = hc.surface.copy(alpha = if (dark) 0.56f else 0.80f),
                contentColor = hc.label,
                disabledContainerColor = Color.Transparent,
                disabledContentColor = hc.tertiaryLabel,
            ),
            border = BorderStroke(0.5.dp, hc.separator),
            contentPadding = contentPadding,
            interactionSource = source,
            content = content,
        )
    }
}

@Composable
fun LinkButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val hc = hcColors
    FeedbackControl(modifier) { feedback, source ->
        TextButton(
            onClick = onClick,
            modifier = feedback,
            enabled = enabled,
            shape = CircleShape,
            colors = ButtonDefaults.textButtonColors(
                contentColor = hc.accent,
                disabledContentColor = hc.tertiaryLabel,
            ),
            contentPadding = contentPadding,
            interactionSource = source,
            content = content,
        )
    }
}

@Composable
fun ActionIcon(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    FeedbackControl(modifier) { feedback, source -> IconButton(onClick, feedback, enabled, interactionSource = source, content = content) }
}

@Composable
fun TonalIcon(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val hc = hcColors
    FeedbackControl(modifier) { feedback, source ->
        FilledTonalIconButton(
            onClick = onClick,
            modifier = feedback,
            enabled = enabled,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = hc.fill,
                contentColor = hc.label,
                disabledContainerColor = hc.fillSecondary,
                disabledContentColor = hc.tertiaryLabel,
            ),
            interactionSource = source,
            content = content,
        )
    }
}

@Composable
fun PrimaryIcon(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val hc = hcColors
    FeedbackControl(modifier) { feedback, source ->
        FilledIconButton(
            onClick = onClick,
            modifier = feedback,
            enabled = enabled,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = hc.accentFill,
                contentColor = hc.onAccentFill,
                disabledContainerColor = hc.fill,
                disabledContentColor = hc.tertiaryLabel,
            ),
            interactionSource = source,
            content = content,
        )
    }
}

@Composable
fun ChoiceChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val bg = if (selected) hc.label else hc.fill
    val fg = if (selected) (if (dark) Color(0xFF1C1C1E) else Color.White) else hc.label
    val chipStyle = MaterialTheme.typography.labelLarge.copy(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
    )
    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 34.dp)
            .clip(CircleShape)
            .background(if (enabled) bg else bg.copy(alpha = 0.48f))
            .then(if (enabled) Modifier.actionFeedback(role = Role.Tab, action = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (enabled) fg else hc.tertiaryLabel,
            LocalTextStyle provides chipStyle,
        ) {
            if (leadingIcon != null) {
                leadingIcon()
                Spacer(Modifier.width(5.dp))
            }
            label()
        }
    }
}

@Composable
fun PromptChip(onClick: () -> Unit, label: @Composable () -> Unit) {
    val hc = hcColors
    val chipStyle = MaterialTheme.typography.labelLarge.copy(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
    )
    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 34.dp)
            .clip(CircleShape)
            .background(hc.fillSecondary)
            .border(0.5.dp, hc.separator, CircleShape)
            .actionFeedback(action = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides hc.label,
            LocalTextStyle provides chipStyle,
        ) {
            label()
        }
    }
}

@Composable
internal fun HcSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val haptic = LocalHapticFeedback.current
    val animated = ValueAnimator.areAnimatorsEnabled()
    val progress by if (animated) {
        animateFloatAsState(if (checked) 1f else 0f, HcMotion.switchSpring(), label = "开关滑块")
    } else {
        rememberUpdatedState(if (checked) 1f else 0f)
    }
    val trackOff = if (dark) Color(0xFF39393D) else Color(0x29767680)
    val trackColor = if (checked) hc.accentFill else trackOff
    val effectiveTrack = if (enabled) trackColor else trackColor.copy(alpha = 0.45f)
    val maxTravelPx = with(LocalDensity.current) { 20.dp.toPx() }
    val thumbColor = (if (checked) hc.onAccentFill else Color.White).copy(alpha = if (enabled) 1f else 0.85f)
    val interactionModifier = if (onCheckedChange != null) {
        modifier
            .sizeIn(minWidth = 51.dp, minHeight = 48.dp)
            .toggleable(
                value = checked,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { next ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(next)
                },
            )
    } else {
        modifier
    }
    Box(
        modifier = interactionModifier,
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = 51.dp, height = 31.dp)
                .clip(CircleShape)
                .background(effectiveTrack)
                .padding(2.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        translationX = progress * maxTravelPx
                    }
                    .size(27.dp)
                    .shadow(
                        elevation = if (enabled) 2.5.dp else 0.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = 0.14f),
                        spotColor = Color.Black.copy(alpha = 0.18f),
                    )
                    .clip(CircleShape)
                    .background(thumbColor),
            )
        }
    }
}

@Composable
internal fun HcSegmentedControl(
    labels: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (labels.isEmpty()) return
    val hc = hcColors
    val dark = LocalDark.current
    val haptic = LocalHapticFeedback.current
    val activeIndex = labels.indexOf(selected).coerceAtLeast(0)
    val animated = ValueAnimator.areAnimatorsEnabled()
    val position by if (animated) {
        animateFloatAsState(activeIndex.toFloat(), HcMotion.indicatorSpring(), label = "分段指示器")
    } else {
        rememberUpdatedState(activeIndex.toFloat())
    }
    val thumbColor = if (dark) Color(0xFF3A3A3C) else Color.White
    val thumbHighlight = if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.04f)
    val outerShape = ContinuousRoundedShape(11.dp)
    val itemShape = ContinuousRoundedShape(8.5.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(hc.fill)
            .padding(3.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    val slotW = size.width / labels.size
                    val thumbW = slotW.coerceAtLeast(0f)
                    val thumbH = size.height.coerceAtLeast(0f)
                    val idx = if (layoutDirection == LayoutDirection.Rtl) (labels.lastIndex - position) else position
                    val left = slotW * idx
                    val radius = 8.5.dp.toPx().coerceAtMost(minOf(thumbW, thumbH) / 2f)
                    val path = buildContinuousRoundedPath(thumbW, thumbH, radius, radius, radius, radius)
                    if (!dark) {
                        translate(left, 1.dp.toPx()) {
                            drawPath(path, Color.Black.copy(alpha = 0.07f))
                        }
                    }
                    translate(left, 0f) {
                        drawPath(path, thumbColor)
                        drawPath(path, thumbHighlight, style = Stroke(maxOf(0.5.dp.toPx(), 1f)))
                    }
                }
                .selectableGroup(),
        ) {
            labels.forEach { label ->
                val isSelected = label == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 32.dp)
                        .clip(itemShape)
                        .selectable(
                            selected = isSelected,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(label)
                                }
                            },
                        )
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) hc.label else hc.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
internal fun HcInsetDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = 0.dp,
) {
    HorizontalDivider(
        modifier = modifier.padding(start = startIndent),
        thickness = 0.5.dp,
        color = hcColors.separator,
    )
}

private val artworkCache = object : LruCache<Pair<Int, Int>, Bitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: Pair<Int, Int>, value: Bitmap): Int = value.allocationByteCount
}

@Composable
fun Artwork(resource: Int, description: String?, modifier: Modifier, size: Dp, scale: ContentScale = ContentScale.Fit) {
    val resources = LocalContext.current.resources
    val pixels = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
    val sample = Integer.highestOneBit((1024 / pixels).coerceAtLeast(1))
    val cacheKey = resource to sample
    val cached = artworkCache.get(cacheKey)
    if (cached != null) {
        Image(remember(cached) { BitmapPainter(cached.asImageBitmap()) }, description, modifier, contentScale = scale)
        return
    }
    val bitmap by key(cacheKey) {
        produceState<Bitmap?>(null) {
            value = artworkCache.get(cacheKey) ?: withContext(Dispatchers.IO) {
                BitmapFactory.decodeResource(resources, resource, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inScaled = false
                })?.also { artworkCache.put(cacheKey, it) }
            }
        }
    }
    val image = bitmap
    if (image == null) Box(modifier)
    else Image(remember(image) { BitmapPainter(image.asImageBitmap()) }, description, modifier, contentScale = scale)
}

/**
 * 通用 LazyColumn 拖动排序控制器：
 * 以稳定 item key 锚定手势，不因索引交换中断拖动，松手后触发持久化回调。
 */
internal class LazyDragReorderState(
    private val listState: LazyListState,
    private val scope: CoroutineScope,
    private val keysProvider: () -> List<Any>,
    private val onMoveItem: (fromIndex: Int, toIndex: Int) -> Unit,
    private val onDragFinished: () -> Unit,
) {
    var draggingKey by mutableStateOf<Any?>(null)
        private set
    var draggingOffsetY by mutableFloatStateOf(0f)
        private set
    private var movedAny = false

    fun isDragging(key: Any): Boolean = draggingKey == key

    fun startDrag(key: Any) {
        draggingKey = key
        draggingOffsetY = 0f
        movedAny = false
    }

    fun dragBy(deltaY: Float): Boolean {
        val key = draggingKey ?: return false
        draggingOffsetY += deltaY
        val keys = keysProvider()
        val currentIdx = keys.indexOf(key)
        if (currentIdx < 0) return false
        val layout = listState.layoutInfo
        val visible = layout.visibleItemsInfo
        val currentInfo = visible.firstOrNull { it.key == key } ?: return false
        val currentTop = currentInfo.offset + draggingOffsetY
        val currentBottom = currentTop + currentInfo.size
        val currentCenter = (currentTop + currentBottom) / 2f

        // 接近视口上下边缘时自动微滚，便于跨屏长距离拖动排序
        val edgeZone = 72f
        val overscroll = when {
            currentBottom > layout.viewportEndOffset - edgeZone && deltaY > 0f -> 18f
            currentTop < layout.viewportStartOffset + edgeZone && deltaY < 0f -> -18f
            else -> 0f
        }
        if (overscroll != 0f) {
            scope.launch { listState.scrollBy(overscroll) }
        }

        if (deltaY > 0f && currentIdx < keys.lastIndex) {
            val nextInfo = visible.firstOrNull { it.key == keys[currentIdx + 1] }
            if (nextInfo != null && currentCenter > nextInfo.offset + nextInfo.size / 2f) {
                onMoveItem(currentIdx, currentIdx + 1)
                draggingOffsetY -= (nextInfo.offset - currentInfo.offset)
                movedAny = true
                return true
            }
        } else if (deltaY < 0f && currentIdx > 0) {
            val prevInfo = visible.firstOrNull { it.key == keys[currentIdx - 1] }
            if (prevInfo != null && currentCenter < prevInfo.offset + prevInfo.size / 2f) {
                onMoveItem(currentIdx, currentIdx - 1)
                draggingOffsetY -= (prevInfo.offset - currentInfo.offset)
                movedAny = true
                return true
            }
        }
        return false
    }

    fun finishDrag() {
        val shouldCommit = draggingKey != null && movedAny
        draggingKey = null
        draggingOffsetY = 0f
        movedAny = false
        if (shouldCommit) onDragFinished()
    }
}

@Composable
internal fun rememberLazyDragReorderState(
    listState: LazyListState,
    keys: List<Any>,
    onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    onDragFinished: () -> Unit,
): LazyDragReorderState {
    val scope = rememberCoroutineScope()
    val latestKeys by rememberUpdatedState(keys)
    val latestMove by rememberUpdatedState(onMove)
    val latestFinish by rememberUpdatedState(onDragFinished)
    return remember(listState) {
        LazyDragReorderState(
            listState = listState,
            scope = scope,
            keysProvider = { latestKeys },
            onMoveItem = { from, to -> latestMove(from, to) },
            onDragFinished = { latestFinish() },
        )
    }
}

internal fun Modifier.dragReorderItem(state: LazyDragReorderState, key: Any): Modifier {
    val active = state.isDragging(key)
    return this
        .zIndex(if (active) 2f else 0f)
        .graphicsLayer {
            if (active) {
                translationY = state.draggingOffsetY
                scaleX = 1.02f
                scaleY = 1.02f
                shadowElevation = 14f
            }
        }
}

@Composable
internal fun Modifier.dragReorderHandle(
    state: LazyDragReorderState,
    key: Any,
    enabled: Boolean = true,
): Modifier {
    if (!enabled) return this
    val haptic = LocalHapticFeedback.current
    return this.pointerInput(state, key) {
        detectDragGestures(
            onDragStart = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                state.startDrag(key)
            },
            onDrag = { change, dragAmount ->
                change.consume()
                if (state.dragBy(dragAmount.y)) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            },
            onDragEnd = { state.finishDrag() },
            onDragCancel = { state.finishDrag() },
        )
    }
}

const val USER_AVATAR_OPTION = "user.avatar_path"

val LocalUserAvatarPath = staticCompositionLocalOf { "" }

private val userAvatarNamePattern = Regex("^user_avatar_[0-9]+\\.jpg$")

private val customAvatarCache = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
}

internal fun isValidUserAvatarName(fileName: String): Boolean = userAvatarNamePattern.matches(fileName)

internal fun userAvatarDirectory(context: Context): File = File(context.applicationContext.filesDir, "avatars")

internal fun userAvatarFile(context: Context, fileName: String): File? =
    if (isValidUserAvatarName(fileName)) File(userAvatarDirectory(context), fileName) else null

internal const val AVATAR_CROP_MIN_ZOOM = 1f
internal const val AVATAR_CROP_MAX_ZOOM = 4f
internal const val AVATAR_EXPORT_SIZE_PX = 512

/** 用户框定头像时的归一化参数：相对正方形取景框的缩放、平移和顺时针旋转角度。 */
internal data class AvatarCropSpec(
    val zoom: Float = 1f,
    val normOffsetX: Float = 0f,
    val normOffsetY: Float = 0f,
    val rotationDegrees: Int = 0,
)

internal fun centerSquareCropBounds(width: Int, height: Int): IntArray {
    val safeW = width.coerceAtLeast(1)
    val safeH = height.coerceAtLeast(1)
    val side = minOf(safeW, safeH)
    val left = (safeW - side) / 2
    val top = (safeH - side) / 2
    return intArrayOf(left, top, side)
}

/** 限制头像拖动平移量，保证图片始终完全覆盖正方形/圆形取景框而不露出空白边缘。 */
internal fun clampAvatarCropOffset(
    imageWidth: Int,
    imageHeight: Int,
    cropSizePx: Float,
    zoom: Float,
    offsetX: Float,
    offsetY: Float,
): Pair<Float, Float> {
    val safeW = imageWidth.coerceAtLeast(1).toFloat()
    val safeH = imageHeight.coerceAtLeast(1).toFloat()
    val safeCrop = cropSizePx.coerceAtLeast(1f)
    val safeZoom = zoom.coerceIn(AVATAR_CROP_MIN_ZOOM, AVATAR_CROP_MAX_ZOOM)
    val baseScale = maxOf(safeCrop / safeW, safeCrop / safeH)
    val dispW = safeW * baseScale * safeZoom
    val dispH = safeH * baseScale * safeZoom
    val maxX = ((dispW - safeCrop) / 2f).coerceAtLeast(0f)
    val maxY = ((dispH - safeCrop) / 2f).coerceAtLeast(0f)
    return offsetX.coerceIn(-maxX, maxX) to offsetY.coerceIn(-maxY, maxY)
}

/** 将取景框内的缩放与归一化平移换算为旋转后图片中的精确正方形像素裁切框 `[left, top, side]`。 */
internal fun computeAvatarCropBounds(
    imageWidth: Int,
    imageHeight: Int,
    spec: AvatarCropSpec,
): IntArray {
    val safeW = imageWidth.coerceAtLeast(1)
    val safeH = imageHeight.coerceAtLeast(1)
    val virtualCrop = 1000f
    val safeZoom = spec.zoom.coerceIn(AVATAR_CROP_MIN_ZOOM, AVATAR_CROP_MAX_ZOOM)
    val (clampedX, clampedY) = clampAvatarCropOffset(
        imageWidth = safeW,
        imageHeight = safeH,
        cropSizePx = virtualCrop,
        zoom = safeZoom,
        offsetX = spec.normOffsetX * virtualCrop,
        offsetY = spec.normOffsetY * virtualCrop,
    )
    val baseScale = maxOf(virtualCrop / safeW, virtualCrop / safeH)
    val totalScale = baseScale * safeZoom
    val dispW = safeW * totalScale
    val dispH = safeH * totalScale
    val leftDisp = (dispW - virtualCrop) / 2f - clampedX
    val topDisp = (dispH - virtualCrop) / 2f - clampedY
    val side = (virtualCrop / totalScale).roundToInt().coerceIn(1, minOf(safeW, safeH))
    val left = (leftDisp / totalScale).roundToInt().coerceIn(0, (safeW - side).coerceAtLeast(0))
    val top = (topDisp / totalScale).roundToInt().coerceIn(0, (safeH - side).coerceAtLeast(0))
    return intArrayOf(left, top, side)
}

internal fun rotateBitmapQuarterTurns(source: Bitmap, degrees: Int): Bitmap {
    val normalized = ((degrees % 360) + 360) % 360
    if (normalized == 0) return source
    val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
}

internal fun saveCustomUserAvatar(
    context: Context,
    uri: Uri,
    crop: AvatarCropSpec = AvatarCropSpec(),
    nowMillis: Long = System.currentTimeMillis(),
): String {
    val app = context.applicationContext
    val decoded = decodeChatImage(app.contentResolver, uri, maxDimension = 1600, software = true)
    val oriented = try {
        rotateBitmapQuarterTurns(decoded, crop.rotationDegrees)
    } finally {
        val normalized = ((crop.rotationDegrees % 360) + 360) % 360
        if (normalized != 0 && !decoded.isRecycled) decoded.recycle()
    }
    val bounds = computeAvatarCropBounds(oriented.width, oriented.height, crop)
    val cropped = try {
        Bitmap.createBitmap(oriented, bounds[0], bounds[1], bounds[2], bounds[2])
    } finally {
        if ((oriented.width != bounds[2] || oriented.height != bounds[2]) && !oriented.isRecycled) {
            oriented.recycle()
        }
    }
    val output = if (cropped.width > AVATAR_EXPORT_SIZE_PX) {
        try {
            cropped.scale(AVATAR_EXPORT_SIZE_PX, AVATAR_EXPORT_SIZE_PX)
        } finally {
            if (!cropped.isRecycled) cropped.recycle()
        }
    } else cropped
    val dir = userAvatarDirectory(app).apply { mkdirs() }
    val fileName = "user_avatar_$nowMillis.jpg"
    val target = File(dir, fileName)
    try {
        FileOutputStream(target).use { out ->
            check(output.compress(Bitmap.CompressFormat.JPEG, 92, out)) { "未能保存所选头像图片。" }
        }
        customAvatarCache.evictAll()
        return fileName
    } finally {
        if (!output.isRecycled) output.recycle()
    }
}

/**
 * 头像自定义框定弹窗：支持双指缩放、单指拖动、底部滑块缩放、90° 旋转与重置居中，
 * 以圆形遮罩实时预览最终在「今日」「我的」「助手」中呈现的效果。
 */
@Composable
internal fun AvatarCropDialog(
    uri: Uri,
    saving: Boolean,
    onConfirm: (AvatarCropSpec) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var loadError by remember(uri) { mutableStateOf<String?>(null) }
    val sourceBitmap by produceState<Bitmap?>(null, uri) {
        loadError = null
        val loaded = withContext(Dispatchers.IO) {
            runCatching { decodeChatImage(context.contentResolver, uri, maxDimension = 800, software = true) }
        }
        loaded.onSuccess { value = it }
            .onFailure { loadError = it.message ?: "无法读取所选图片，请换一张图片重试。" }
    }
    var rotationDegrees by remember(uri) { mutableIntStateOf(0) }
    var zoom by remember(uri) { mutableFloatStateOf(1f) }
    var offsetX by remember(uri) { mutableFloatStateOf(0f) }
    var offsetY by remember(uri) { mutableFloatStateOf(0f) }
    var cropSizePx by remember { mutableFloatStateOf(1f) }

    val orientedBitmap by produceState<Bitmap?>(null, sourceBitmap, rotationDegrees) {
        val base = sourceBitmap
        value = if (base == null || base.isRecycled) {
            null
        } else if (rotationDegrees % 360 == 0) {
            base
        } else {
            withContext(Dispatchers.Default) { rotateBitmapQuarterTurns(base, rotationDegrees) }
        }
    }
    val activeOrientedBitmap = orientedBitmap
    DisposableEffect(sourceBitmap, activeOrientedBitmap) {
        onDispose {
            if (activeOrientedBitmap != null && activeOrientedBitmap !== sourceBitmap && !activeOrientedBitmap.isRecycled) {
                activeOrientedBitmap.recycle()
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            shape = RoundedCornerShape(26.dp),
            color = colors.surface,
            tonalElevation = 6.dp,
            shadowElevation = 14.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("框定头像区域", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                        Muted("拖动或双指缩放图片，调整圆形取景范围。", small = true)
                    }
                    ActionIcon(onClick = { if (!saving) onDismiss() }, enabled = !saving) {
                        Icon(AppIcons.Close, "关闭")
                    }
                }

                BoxWithConstraints(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    val frameDp = minOf(maxWidth, 300.dp).coerceAtLeast(200.dp)
                    val framePx = with(LocalDensity.current) { frameDp.toPx() }
                    LaunchedEffect(framePx) {
                        if (framePx > 0f) cropSizePx = framePx
                    }
                    Box(
                        modifier = Modifier
                            .size(frameDp)
                            .clip(ContinuousRoundedShape(20.dp))
                            .background(Color(0xFF111113))
                            .clipToBounds(),
                        contentAlignment = Alignment.Center,
                    ) {
                        val bmp = orientedBitmap
                        when {
                            bmp != null && !bmp.isRecycled -> {
                                val imgW = bmp.width
                                val imgH = bmp.height
                                val baseScale = maxOf(framePx / imgW.coerceAtLeast(1), framePx / imgH.coerceAtLeast(1))
                                val density = LocalDensity.current
                                val dispWidthDp = with(density) { (imgW * baseScale).toDp() }
                                val dispHeightDp = with(density) { (imgH * baseScale).toDp() }
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(imgW, imgH, framePx) {
                                            detectTransformGestures { _, pan, gestureZoom, _ ->
                                                val nextZoom = (zoom * gestureZoom).coerceIn(AVATAR_CROP_MIN_ZOOM, AVATAR_CROP_MAX_ZOOM)
                                                val (cx, cy) = clampAvatarCropOffset(
                                                    imageWidth = imgW,
                                                    imageHeight = imgH,
                                                    cropSizePx = framePx,
                                                    zoom = nextZoom,
                                                    offsetX = offsetX + pan.x,
                                                    offsetY = offsetY + pan.y,
                                                )
                                                zoom = nextZoom
                                                offsetX = cx
                                                offsetY = cy
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        painter = remember(bmp) { BitmapPainter(bmp.asImageBitmap()) },
                                        contentDescription = "待框定头像预览",
                                        contentScale = ContentScale.FillBounds,
                                        modifier = Modifier
                                            .requiredSize(dispWidthDp, dispHeightDp)
                                            .graphicsLayer {
                                                scaleX = zoom
                                                scaleY = zoom
                                                translationX = offsetX
                                                translationY = offsetY
                                            },
                                    )
                                }
                                Canvas(Modifier.fillMaxSize()) {
                                    val radius = size.minDimension / 2f
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    val maskPath = Path().apply {
                                        fillType = PathFillType.EvenOdd
                                        addRect(Rect(0f, 0f, size.width, size.height))
                                        addOval(
                                            Rect(
                                                left = center.x - radius,
                                                top = center.y - radius,
                                                right = center.x + radius,
                                                bottom = center.y + radius,
                                            ),
                                        )
                                    }
                                    drawPath(maskPath, color = Color.Black.copy(alpha = 0.56f))
                                    drawCircle(
                                        color = Color.White.copy(alpha = 0.92f),
                                        radius = radius - 1.dp.toPx(),
                                        center = center,
                                        style = Stroke(width = 2.dp.toPx()),
                                    )
                                }
                            }
                            loadError != null -> {
                                Text(
                                    text = loadError ?: "无法加载图片",
                                    color = colors.error,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                            else -> CircularProgressIndicator()
                        }
                    }
                }

                if (activeOrientedBitmap != null && !activeOrientedBitmap.isRecycled) {
                    val imgW = activeOrientedBitmap.width
                    val imgH = activeOrientedBitmap.height
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Muted("缩放倍率", small = true)
                            Muted("${String.format(java.util.Locale.ROOT, "%.1f", zoom)}x", small = true)
                        }
                        Slider(
                            value = zoom,
                            onValueChange = { nextZoom ->
                                val (cx, cy) = clampAvatarCropOffset(
                                    imageWidth = imgW,
                                    imageHeight = imgH,
                                    cropSizePx = cropSizePx,
                                    zoom = nextZoom,
                                    offsetX = offsetX,
                                    offsetY = offsetY,
                                )
                                zoom = nextZoom
                                offsetX = cx
                                offsetY = cy
                            },
                            valueRange = AVATAR_CROP_MIN_ZOOM..AVATAR_CROP_MAX_ZOOM,
                            enabled = !saving,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlineButton(
                                onClick = {
                                    rotationDegrees = (rotationDegrees + 90) % 360
                                    zoom = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                },
                                enabled = !saving,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("旋转 90°")
                            }
                            OutlineButton(
                                onClick = {
                                    zoom = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                },
                                enabled = !saving && (zoom > 1.01f || offsetX != 0f || offsetY != 0f),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("重置居中")
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlineButton(
                        onClick = onDismiss,
                        enabled = !saving,
                        modifier = Modifier.weight(1f),
                    ) { Text("取消") }
                    PrimaryButton(
                        onClick = {
                            val safeCrop = cropSizePx.coerceAtLeast(1f)
                            onConfirm(
                                AvatarCropSpec(
                                    zoom = zoom,
                                    normOffsetX = offsetX / safeCrop,
                                    normOffsetY = offsetY / safeCrop,
                                    rotationDegrees = rotationDegrees,
                                ),
                            )
                        },
                        enabled = !saving && orientedBitmap != null && loadError == null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (saving) "保存中…" else "使用此头像")
                    }
                }
            }
        }
    }
}

internal fun pruneOldUserAvatars(context: Context, keepFileName: String) {
    val dir = userAvatarDirectory(context)
    dir.listFiles()?.forEach { file ->
        if (file.isFile && isValidUserAvatarName(file.name) && file.name != keepFileName) {
            runCatching { file.delete() }
        }
    }
    if (keepFileName.isEmpty()) customAvatarCache.evictAll()
}

@Composable
internal fun CustomUserAvatarImage(
    fileName: String,
    description: String?,
    modifier: Modifier,
    fallback: @Composable () -> Unit,
) {
    val cached = customAvatarCache.get(fileName)
    if (cached != null) {
        Image(
            painter = remember(cached) { BitmapPainter(cached.asImageBitmap()) },
            contentDescription = description,
            modifier = modifier,
            contentScale = ContentScale.Crop,
        )
        return
    }
    val context = LocalContext.current
    val bitmap by key(fileName) {
        produceState<Bitmap?>(null) {
            value = customAvatarCache.get(fileName) ?: withContext(Dispatchers.IO) {
                val file = userAvatarFile(context, fileName) ?: return@withContext null
                if (!file.isFile) return@withContext null
                runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()?.also {
                    customAvatarCache.put(fileName, it)
                }
            }
        }
    }
    val loaded = bitmap
    if (loaded == null) fallback()
    else Image(
        painter = remember(loaded) { BitmapPainter(loaded.asImageBitmap()) },
        contentDescription = description,
        modifier = modifier,
        contentScale = ContentScale.Crop,
    )
}

/**
 * 长滑动界面顶部/底部柔和渐进渐出过渡遮罩：
 * 仅在对应方向存在可滚动内容时平滑显现，不拦截任何触控事件。
 * 一级页底部渐隐由宿主层严格收敛在悬浮导航栏及以下，避免溢出到导航栏上方遮挡正文。
 */
@Composable
internal fun BoxScope.ScrollEdgeFades(
    showTop: Boolean,
    showBottom: Boolean,
    topColor: Color = MaterialTheme.colorScheme.background,
    bottomColor: Color = MaterialTheme.colorScheme.background,
    topHeight: Dp = 20.dp,
    bottomHeight: Dp = 22.dp,
    bottomOffset: Dp = 0.dp,
) {
    val animate = ValueAnimator.areAnimatorsEnabled()
    val topAlpha by animateFloatAsState(
        targetValue = if (showTop) 1f else 0f,
        animationSpec = tween(if (animate) 180 else 0),
        label = "顶部渐隐过渡",
    )
    val bottomAlpha by animateFloatAsState(
        targetValue = if (showBottom) 1f else 0f,
        animationSpec = tween(if (animate) 180 else 0),
        label = "底部渐隐过渡",
    )
    if (topAlpha > 0.01f && topHeight > 0.dp) {
        val topBrush = Brush.verticalGradient(
            0.0f to topColor.copy(alpha = 0.98f * topAlpha),
            0.28f to topColor.copy(alpha = 0.88f * topAlpha),
            0.52f to topColor.copy(alpha = 0.62f * topAlpha),
            0.74f to topColor.copy(alpha = 0.30f * topAlpha),
            0.90f to topColor.copy(alpha = 0.09f * topAlpha),
            1.0f to Color.Transparent,
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(topHeight)
                .background(topBrush),
        )
    }
    if (bottomAlpha > 0.01f && bottomHeight > 0.dp) {
        val bottomBrush = Brush.verticalGradient(
            0.0f to Color.Transparent,
            0.16f to bottomColor.copy(alpha = 0.10f * bottomAlpha),
            0.40f to bottomColor.copy(alpha = 0.34f * bottomAlpha),
            0.66f to bottomColor.copy(alpha = 0.68f * bottomAlpha),
            0.86f to bottomColor.copy(alpha = 0.90f * bottomAlpha),
            1.0f to bottomColor.copy(alpha = 0.98f * bottomAlpha),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(bottomHeight + bottomOffset)
                .background(bottomBrush),
        )
    }
}
